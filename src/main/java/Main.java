import java.io.*;
import java.nio.file.*;
import java.util.*;

public class Main {

    private static final Set<String> BUILTINS =
            Set.of("echo", "exit", "type", "pwd", "cd");

    public static void main(String[] args) throws Exception {

        BufferedReader reader =
                new BufferedReader(new InputStreamReader(System.in));

        Path currentDirectory =
                Paths.get(System.getProperty("user.dir"))
                        .toAbsolutePath()
                        .normalize();

        while (true) {

            System.out.print("$ ");
            System.out.flush();

            String input = reader.readLine();

            if (input == null) {
                break;
            }

            if (input.trim().isEmpty()) {
                continue;
            }

            List<String> tokens = parseCommand(input);

            if (tokens.isEmpty()) {
                continue;
            }

            String command = tokens.get(0);

            // exit
            if (command.equals("exit")) {
                if (tokens.size() == 1 ||
                        (tokens.size() == 2 &&
                                tokens.get(1).equals("0"))) {
                    System.exit(0);
                }
                continue;
            }

            // echo
            if (command.equals("echo")) {

                for (int i = 1; i < tokens.size(); i++) {
                    if (i > 1) {
                        System.out.print(" ");
                    }
                    System.out.print(tokens.get(i));
                }

                System.out.println();
                continue;
            }

            // pwd
            if (command.equals("pwd")) {
                System.out.println(currentDirectory);
                continue;
            }

            // cd
            if (command.equals("cd")) {

                if (tokens.size() < 2) {
                    continue;
                }

                String dir = tokens.get(1);
                Path target;

                if (dir.equals("~")) {

                    target = Paths.get(System.getenv("HOME"));

                } else if (Paths.get(dir).isAbsolute()) {

                    target = Paths.get(dir);

                } else {

                    target = currentDirectory.resolve(dir);
                }

                target = target.normalize();

                if (Files.exists(target)
                        && Files.isDirectory(target)) {

                    currentDirectory = target;

                } else {

                    System.out.println(
                            "cd: " + dir +
                                    ": No such file or directory");
                }

                continue;
            }

            // type
            if (command.equals("type")) {

                if (tokens.size() < 2) {
                    continue;
                }

                String targetCommand = tokens.get(1);

                if (BUILTINS.contains(targetCommand)) {

                    System.out.println(
                            targetCommand +
                                    " is a shell builtin");

                } else {

                    File executable =
                            findExecutable(targetCommand);

                    if (executable != null) {

                        System.out.println(
                                targetCommand +
                                        " is " +
                                        executable.getAbsolutePath());

                    } else {

                        System.out.println(
                                targetCommand +
                                        ": not found");
                    }
                }

                continue;
            }

            // external commands
            File executable = findExecutable(command);

            if (executable == null) {

                System.out.println(
                        command + ": command not found");
                continue;
            }

            try {

                String[] cmd =
                        tokens.toArray(new String[0]);

                ProcessBuilder pb =
                        new ProcessBuilder(cmd);

                pb.directory(currentDirectory.toFile());
                pb.inheritIO();

                Process process = pb.start();
                process.waitFor();

            } catch (Exception e) {

                System.out.println(
                        command + ": command not found");
            }
        }
    }

    private static List<String> parseCommand(String input) {

        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();

        boolean inSingleQuotes = false;
        boolean inDoubleQuotes = false;

        for (int i = 0; i < input.length(); i++) {

            char c = input.charAt(i);

            // backslash inside double quotes
            if (c == '\\' && inDoubleQuotes) {

                if (i + 1 < input.length()) {

                    char next = input.charAt(i + 1);

                    if (next == '"' || next == '\\') {
                        current.append(next);
                        i++;
                        continue;
                    }

                    current.append('\\');
                    continue;
                }
            }

            // backslash outside quotes
            if (c == '\\'
                    && !inSingleQuotes
                    && !inDoubleQuotes) {

                if (i + 1 < input.length()) {
                    current.append(input.charAt(i + 1));
                    i++;
                }

                continue;
            }

            // single quotes
            if (c == '\'' && !inDoubleQuotes) {
                inSingleQuotes = !inSingleQuotes;
                continue;
            }

            // double quotes
            if (c == '"' && !inSingleQuotes) {
                inDoubleQuotes = !inDoubleQuotes;
                continue;
            }

            // whitespace separator
            if (Character.isWhitespace(c)
                    && !inSingleQuotes
                    && !inDoubleQuotes) {

                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current.setLength(0);
                }

            } else {

                current.append(c);
            }
        }

        if (current.length() > 0) {
            tokens.add(current.toString());
        }

        return tokens;
    }

    private static File findExecutable(String command) {

        String path = System.getenv("PATH");

        if (path == null || path.isEmpty()) {
            return null;
        }

        for (String dir : path.split(File.pathSeparator)) {

            File file = new File(dir, command);

            if (file.exists()
                    && file.isFile()
                    && file.canExecute()) {

                return file;
            }
        }

        return null;
    }
}