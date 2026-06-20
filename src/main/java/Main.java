import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Scanner;

public class Main {

    static class ParsedCommand {

        List<String> args = new ArrayList<>();

        String outputFile = null;
        String errorFile = null;

        boolean appendOutput = false;
        boolean appendError = false;
    }

    private static ParsedCommand parseRedirection(List<String> parts) {
        ParsedCommand cmd = new ParsedCommand();

        for (int i = 0; i < parts.size(); i++) {
            String token = parts.get(i);

            if (token.equals(">") || token.equals("1>")) {
                if (i + 1 < parts.size()) {
                    cmd.outputFile = parts.get(i + 1);
                    cmd.appendOutput = false;
                }
                break;
            }

            if (token.equals(">>") || token.equals("1>>")) {
                if (i + 1 < parts.size()) {
                    cmd.outputFile = parts.get(i + 1);
                    cmd.appendOutput = true;
                }
                break;
            }

            if (token.equals("2>")) {
                if (i + 1 < parts.size()) {
                    cmd.errorFile = parts.get(i + 1);
                    cmd.appendError = false;
                }
                break;
            }

            if (token.equals("2>>")) {
                if (i + 1 < parts.size()) {
                    cmd.errorFile = parts.get(i + 1);
                    cmd.appendError = true;
                }
                break;
            }

            cmd.args.add(token);
        }

        return cmd;
    }

    private static Path findExecutable(String command) {
        String pathEnv = System.getenv("PATH");

        for (String dir : pathEnv.split(File.pathSeparator)) {
            Path path = Path.of(dir, command);

            if (Files.exists(path) && Files.isExecutable(path)) {
                return path;
            }
        }

        return null;
    }

    private static List<String> parseCommand(String input) {
        List<String> args = new ArrayList<>();

        StringBuilder current = new StringBuilder();

        boolean inSingleQuotes = false;
        boolean inDoubleQuotes = false;

        for (int i = 0; i < input.length(); i++) {
            char ch = input.charAt(i);

            // Backslash outside quotes
            if (ch == '\\' && !inSingleQuotes && !inDoubleQuotes) {
                if (i + 1 < input.length()) {
                    current.append(input.charAt(i + 1));
                    i++;
                }
            } // Backslash inside double quotes
            else if (ch == '\\' && inDoubleQuotes) {
                if (i + 1 < input.length()) {
                    char next = input.charAt(i + 1);

                    if (next == '"' || next == '\\') {
                        current.append(next);
                        i++;
                    } else {
                        current.append('\\');
                    }
                } else {
                    current.append('\\');
                }
            } // Single quotes
            else if (ch == '\'' && !inDoubleQuotes) {
                inSingleQuotes = !inSingleQuotes;
            } // Double quotes
            else if (ch == '"' && !inSingleQuotes) {
                inDoubleQuotes = !inDoubleQuotes;
            } // Argument separator
            else if (Character.isWhitespace(ch)
                    && !inSingleQuotes
                    && !inDoubleQuotes) {

                if (current.length() > 0) {
                    args.add(current.toString());
                    current.setLength(0);
                }
            } else {
                current.append(ch);
            }
        }

        if (current.length() > 0) {
            args.add(current.toString());
        }

        return args;
    }

    private static boolean isBuiltin(String cmd) {
        return cmd.equals("echo")
                || cmd.equals("type")
                || cmd.equals("pwd");
    }

    private static String executeBuiltin(
            List<String> cmd,
            Path currentDirectory) {

        String command = cmd.get(0);

        if (command.equals("echo")) {

            StringBuilder sb = new StringBuilder();

            for (int i = 1; i < cmd.size(); i++) {
                if (i > 1) {
                    sb.append(" ");
                }
                sb.append(cmd.get(i));
            }

            return sb + System.lineSeparator();
        }

        if (command.equals("pwd")) {
            return currentDirectory.toAbsolutePath()
                    + System.lineSeparator();
        }

        if (command.equals("type")) {

            if (cmd.size() < 2) {
                return "";
            }

            String target = cmd.get(1);

            if (target.equals("exit")
                    || target.equals("echo")
                    || target.equals("type")
                    || target.equals("pwd")
                    || target.equals("cd")
                    || target.equals("jobs")) {

                return target + " is a shell builtin"
                        + System.lineSeparator();
            }

            Path executable = findExecutable(target);

            if (executable != null) {
                return target + " is " + executable
                        + System.lineSeparator();
            }

            return target + ": not found"
                    + System.lineSeparator();
        }

        return "";
    }

    static class Job {

        int id;
        long pid;
        String command;
        Process process;

        Job(int id, Process process, String command) {
            this.id = id;
            this.pid = process.pid();
            this.command = command;
            this.process = process;
        }
    }

    private static void reapJobs(List<Job> jobs) {

        List<Job> jobsToRemove = new ArrayList<>();

        int totalJobs = jobs.size();

        for (int i = 0; i < totalJobs; i++) {

            Job job = jobs.get(i);

            if (!job.process.isAlive()) {

                char marker = ' ';

                if (i == totalJobs - 1) {
                    marker = '+';
                } else if (i == totalJobs - 2) {
                    marker = '-';
                }

                String cmd = job.command;

                if (cmd.endsWith(" &")) {
                    cmd = cmd.substring(0, cmd.length() - 2);
                }

                System.out.printf(
                        "[%d]%c  %-24s%s%n",
                        job.id,
                        marker,
                        "Done",
                        cmd
                );

                jobsToRemove.add(job);
            }
        }

        jobs.removeAll(jobsToRemove);
    }

    private static int getNextJobId(List<Job> jobs) {

        int id = 1;

        while (true) {

            boolean found = false;

            for (Job job : jobs) {
                if (job.id == id) {
                    found = true;
                    break;
                }
            }

            if (!found) {
                return id;
            }

            id++;
        }
    }

    private static void executePipeline(
            List<List<String>> commands,
            Path currentDirectory) throws Exception {

        boolean hasBuiltin = false;

        for (List<String> cmd : commands) {
            if (isBuiltin(cmd.get(0))) {
                hasBuiltin = true;
                break;
            }
        }

        // Fast path: all commands are external
        if (!hasBuiltin) {

            List<ProcessBuilder> builders = new ArrayList<>();

            for (List<String> cmd : commands) {

                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.directory(currentDirectory.toFile());
                pb.redirectError(ProcessBuilder.Redirect.INHERIT);

                builders.add(pb);
            }

            builders.get(builders.size() - 1)
                    .redirectOutput(ProcessBuilder.Redirect.INHERIT);

            List<Process> processes
                    = ProcessBuilder.startPipeline(builders);

            processes.get(processes.size() - 1).waitFor();
            return;
        }

        // fallback for builtin pipelines
        String input = "";

        for (List<String> cmd : commands) {

            String output;

            if (isBuiltin(cmd.get(0))) {

                output = executeBuiltin(cmd, currentDirectory);

            } else {

                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.directory(currentDirectory.toFile());

                Process p = pb.start();

                if (!input.isEmpty()) {
                    try (var stdin = p.getOutputStream()) {
                        stdin.write(input.getBytes());
                    }
                }

                output = new String(
                        p.getInputStream().readAllBytes()
                );

                p.waitFor();
            }

            input = output;
        }

        System.out.print(input);
    }

    private static void reapJobsSilent(List<Job> jobs) {
        jobs.removeIf(job -> !job.process.isAlive());
    }

    public static void main(String[] args) throws Exception {
        List<Job> jobs = new ArrayList<>();

        Scanner sc = new Scanner(System.in);
        Path currentDirectory = Path.of(System.getProperty("user.dir"));

        while (true) {
            reapJobs(jobs);
            System.out.print("$ ");
            String input = sc.nextLine();

            List<String> tokens = parseCommand(input);

            if (tokens.isEmpty()) {
                continue;
            }

            ParsedCommand parsed = parseRedirection(tokens);
            List<String> parts = parsed.args;
            List<List<String>> commands = new ArrayList<>();

            List<String> current = new ArrayList<>();

            for (String token : parts) {

                if (token.equals("|")) {
                    commands.add(current);
                    current = new ArrayList<>();
                } else {
                    current.add(token);
                }
            }

            commands.add(current);
            if (parts.contains("|")) {

                executePipeline(commands, currentDirectory);
                continue;
            }
            boolean background = false;

            if (!parts.isEmpty() && parts.get(parts.size() - 1).equals("&")) {
                background = true;
                parts.remove(parts.size() - 1);
            }

            if (parts.isEmpty()) {
                continue;
            }

            String command = parts.get(0);

            // exit
            if (command.equals("exit")) {
                return;
            } // echo
            else if (command.equals("echo")) {
                StringBuilder sb = new StringBuilder();

                for (int i = 1; i < parts.size(); i++) {
                    if (i > 1) {
                        sb.append(" ");
                    }
                    sb.append(parts.get(i));
                }

                String output = sb.toString();

                if (parsed.outputFile != null) {
                    Path file = currentDirectory.resolve(parsed.outputFile);

                    if (parsed.appendOutput) {
                        Files.writeString(
                                file,
                                output + System.lineSeparator(),
                                java.nio.file.StandardOpenOption.CREATE,
                                java.nio.file.StandardOpenOption.APPEND
                        );
                    } else {
                        Files.writeString(
                                file,
                                output + System.lineSeparator()
                        );
                    }
                } else {
                    System.out.println(output);
                }

                if (parsed.errorFile != null) {
                    Path errFile = currentDirectory.resolve(parsed.errorFile);

                    if (parsed.appendError) {
                        Files.writeString(
                                errFile,
                                "",
                                java.nio.file.StandardOpenOption.CREATE,
                                java.nio.file.StandardOpenOption.APPEND
                        );
                    } else {
                        Files.writeString(errFile, "");
                    }
                }
                reapJobs(jobs);
            } else if (command.equals("jobs")) {

                List<Job> jobsToRemove = new ArrayList<>();

                int totalJobs = jobs.size();

                for (int i = 0; i < totalJobs; i++) {

                    Job job = jobs.get(i);

                    char marker = ' ';

                    if (i == totalJobs - 1) {
                        marker = '+';
                    } else if (i == totalJobs - 2) {
                        marker = '-';
                    }

                    if (job.process.isAlive()) {

                        System.out.printf(
                                "[%d]%c  %-24s%s%n",
                                job.id,
                                marker,
                                "Running",
                                job.command
                        );

                    } else {

                        String cmd = job.command;

                        if (cmd.endsWith(" &")) {
                            cmd = cmd.substring(0, cmd.length() - 2);
                        }

                        System.out.printf(
                                "[%d]%c  %-24s%s%n",
                                job.id,
                                marker,
                                "Done",
                                cmd
                        );

                        jobsToRemove.add(job);
                    }
                }

                jobs.removeAll(jobsToRemove);
            }// pwd
            else if (command.equals("pwd")) {
                System.out.println(currentDirectory.toAbsolutePath());
                reapJobs(jobs);
            } // cd
            else if (command.equals("cd")) {

                if (parts.size() < 2) {
                    continue;
                }

                String dir = parts.get(1);

                Path target;

                if (dir.equals("~")) {
                    target = Path.of(System.getenv("HOME"));
                } else if (Path.of(dir).isAbsolute()) {
                    target = Path.of(dir);
                } else {
                    target = currentDirectory.resolve(dir);
                }

                target = target.normalize();

                if (Files.exists(target) && Files.isDirectory(target)) {
                    currentDirectory = target;
                } 
                else {
                    System.out.println("cd: " + dir + ": No such file or directory");
                }
                reapJobs(jobs);
            } // type
            else if (command.equals("type")) {

                if (parts.size() < 2) {
                    continue;
                }

                String cmd = parts.get(1);

                if (cmd.equals("exit")
                        || cmd.equals("echo")
                        || cmd.equals("type")
                        || cmd.equals("pwd")
                        || cmd.equals("cd")
                        || cmd.equals("jobs")) {

                    System.out.println(cmd + " is a shell builtin");
                } else {

                    Path executable = findExecutable(cmd);

                    if (executable != null) {
                        System.out.println(cmd + " is " + executable);
                    } else {
                        System.out.println(cmd + ": not found");
                    }
                }
                reapJobs(jobs);
            } // external command
            else {

                Path executable = findExecutable(command);

                if (executable == null) {
                    System.out.println(command + ": command not found");
                } else {

                    ProcessBuilder pb = new ProcessBuilder(parts);
                    pb.directory(currentDirectory.toFile());
                    if (parsed.outputFile != null) {
                        if (parsed.appendOutput) {
                            pb.redirectOutput(
                                    ProcessBuilder.Redirect.appendTo(
                                            currentDirectory.resolve(parsed.outputFile).toFile()
                                    )
                            );
                        } else {
                            pb.redirectOutput(
                                    currentDirectory.resolve(parsed.outputFile).toFile()
                            );
                        }
                    }

                    if (parsed.errorFile != null) {
                        if (parsed.appendError) {
                            pb.redirectError(
                                    ProcessBuilder.Redirect.appendTo(
                                            currentDirectory.resolve(parsed.errorFile).toFile()
                                    )
                            );
                        } else {
                            pb.redirectError(
                                    currentDirectory.resolve(parsed.errorFile).toFile()
                            );
                        }
                    }

                    if (parsed.outputFile == null && parsed.errorFile == null) {
                        pb.inheritIO();
                    } else {
                        if (parsed.outputFile == null) {
                            pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                        }

                        if (parsed.errorFile == null) {
                            pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                        }
                    }

                    Process process = pb.start();

                    if (background) {
                        int jobId = getNextJobId(jobs);

                        jobs.add(
                                new Job(
                                        jobId,
                                        process,
                                        String.join(" ", parts) + " &"
                                )
                        );

                        System.out.println("[" + jobId + "] " + process.pid());
                    } else {
                        process.waitFor();
                        reapJobs(jobs);
                    }
                }
            }
        }
    }
}