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

            input = input.trim();

            if (input.isEmpty()) {
                continue;
            }

            // exit
            if (input.equals("exit") || input.equals("exit 0")) {
                System.exit(0);
            }

            // echo
            if (input.startsWith("echo ")) {
                System.out.println(input.substring(5));
                continue;
            }

            // pwd
            if (input.equals("pwd")) {
                System.out.println(currentDirectory);
                continue;
            }

            // cd
            if (input.startsWith("cd ")) {

                String dir = input.substring(3).trim();
                Path target;

                if (dir.equals("~")) {

                    String home = System.getenv("HOME");
                    target = Paths.get(home);

                } else if (Paths.get(dir).isAbsolute()) {

                    target = Paths.get(dir);

                } else {

                    target = currentDirectory.resolve(dir);
                }

                target = target.normalize();

                if (Files.exists(target) && Files.isDirectory(target)) {
                    currentDirectory = target;
                } else {
                    System.out.println(
                            "cd: " + dir + ": No such file or directory");
                }

                continue;
            }

            // type
            if (input.startsWith("type ")) {

                String command = input.substring(5).trim();

                if (BUILTINS.contains(command)) {
                    System.out.println(command + " is a shell builtin");
                    continue;
                }

                File executable = findExecutable(command);

                if (executable != null) {
                    System.out.println(
                            command + " is " +
                            executable.getAbsolutePath());
                } else {
                    System.out.println(command + ": not found");
                }

                continue;
            }

            // external command execution
            String[] parts = input.split("\\s+");
            String command = parts[0];

            File executable = findExecutable(command);

            if (executable == null) {
                System.out.println(command + ": command not found");
                continue;
            }

            try {

                ProcessBuilder pb = new ProcessBuilder(parts);

                pb.directory(currentDirectory.toFile());
                pb.inheritIO();

                Process process = pb.start();
                process.waitFor();

            } catch (Exception e) {
                System.out.println(command + ": command not found");
            }
        }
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