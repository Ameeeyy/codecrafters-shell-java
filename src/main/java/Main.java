import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.File;
import java.util.Set;

public class Main {
    public static void main(String[] args) throws IOException {
        BufferedReader reader = new BufferedReader(
                new InputStreamReader(System.in));

        Set<String> builtins = Set.of("echo", "exit", "type");

        while (true) {
            System.out.print("$ ");
            System.out.flush();

            String input = reader.readLine();

            if (input == null) {
                break;
            }

            if (input.equals("exit") || input.equals("exit 0")) {
                System.exit(0);
            }

            else if (input.startsWith("echo ")) {
                System.out.println(input.substring(5));
            }

            else if (input.startsWith("type ")) {
                String command = input.substring(5);

                // Check builtins first
                if (builtins.contains(command)) {
                    System.out.println(command + " is a shell builtin");
                    continue;
                }

                // Search PATH
                String pathEnv = System.getenv("PATH");
                String[] directories = pathEnv.split(File.pathSeparator);

                boolean found = false;

                for (String dir : directories) {
                    File file = new File(dir, command);

                    if (file.exists() && file.isFile() && file.canExecute()) {
                        System.out.println(command + " is " + file.getAbsolutePath());
                        found = true;
                        break;
                    }
                }

                if (!found) {
                    System.out.println(command + ": not found");
                }
            }

            else {
                System.out.println(input + ": command not found");
            }
        }
    }
}