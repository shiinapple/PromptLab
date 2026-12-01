package cn.shiinapple.promptpractice.ops;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Arrays;

import cn.shiinapple.promptpractice.auth.Accounts;
import cn.shiinapple.promptpractice.maintenance.RunMaintenance;
import cn.shiinapple.promptpractice.practice.PracticeError;
import cn.shiinapple.promptpractice.problem.ProblemImporter;
import org.springframework.stereotype.Component;

@Component
public class Operations {
    private final Accounts accounts;

    private final RunMaintenance maintenance;
    private final BackupFiles backups;
    private final ProblemImporter problems;

    Operations(Accounts accounts, RunMaintenance maintenance, BackupFiles backups, ProblemImporter problems) {
        this.accounts = accounts;
        this.maintenance = maintenance;
        this.backups = backups;
        this.problems = problems;
    }

    public int execute(String[] args) {
        try {
            if (args.length == 1 && "maintain".equals(args[0])) {
                System.out.println(maintenance.sweep());
            } else if (args.length == 2) {
                switch (args[0]) {
                    case "create-user" -> createUser(args[1]);
                    case "disable-user" -> accounts.disable(args[1]);
                    case "delete-user" -> accounts.deleteDisabled(args[1]);
                    case "backup" -> System.out.println(backups.backup(Path.of(args[1])));
                    case "import-problems" -> {
                        var result = problems.importDirectory(Path.of(args[1]));
                        System.out.println("Imported " + result.added() + " new of " + result.versions() + " problem versions");
                    }
                                    default -> { return usage(); }
                }
            } else {
                return usage();
            }
            return 0;
        } catch (InvalidPathException error) {
            System.err.println("Invalid backup directory path");
        } catch (PracticeError error) {
            System.err.println(switch (error.getMessage()) {
                case "EMAIL_ALREADY_EXISTS" -> "EMAIL_ALREADY_EXISTS";
                case "RESOURCE_NOT_FOUND" -> "RESOURCE_NOT_FOUND";
                case "ACCOUNT_NOT_DISABLED_OR_MISSING" -> "ACCOUNT_NOT_DISABLED_OR_MISSING";
                case "TEMPORARILY_UNAVAILABLE" -> "TEMPORARILY_UNAVAILABLE";
                case null, default -> "Operation failed: PracticeError";
            });
        } catch (IllegalArgumentException error) {
            System.err.println("Invalid argument. Check the email and password (12 to 256 characters) or the backup directory.");
        } catch (IOException | SQLException | RuntimeException error) {
            System.err.println("Operation failed: " + error.getClass().getSimpleName());
        }
        return 1;
    }

    public static int restore(String[] args) {
        if (args.length != 3) {
            System.err.println("Usage: --ops restore BACKUP_FILE NEW_DIRECTORY");
            return 1;
        }
        try {
            var restored = BackupFiles.restore(Path.of(args[1]), Path.of(args[2]));
            System.out.println("Restored and verified " + restored.database());
            System.out.println("Row counts " + restored.rowCounts());
            return 0;
        } catch (IOException | SQLException | RuntimeException error) {
            System.err.println("Restore failed: " + error.getClass().getSimpleName());
            return 1;
        }
    }

    private static int usage() {
        System.err.print("""
                Usage: --ops create-user EMAIL | disable-user EMAIL | delete-user EMAIL
                       --ops maintain | backup DIRECTORY | restore BACKUP_FILE NEW_DIRECTORY
                       --ops import-problems CONTENT_DIRECTORY
                """);
        return 1;
    }

    private void createUser(String email) throws IOException {
        char[] password;
        if (System.console() != null) {
            password = System.console().readPassword("Password: ");
            if (password == null) throw new IOException("Missing input");
        } else {
            byte[] bytes = new byte[1025];
            try {
                int end = 0;
                while (end < bytes.length) {
                    int next = System.in.read();
                    if (next == '\n' || next == -1) break;
                    bytes[end++] = (byte) next;
                }
                if (end == bytes.length) throw new IOException("Input is too long");
                if (end > 0 && bytes[end - 1] == '\r') end--;
                var decoded = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes, 0, end));
                password = new char[decoded.remaining()];
                decoded.get(password);
                if (decoded.hasArray()) Arrays.fill(decoded.array(), '\0');
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }
        try {
            System.out.println(accounts.create(email, CharBuffer.wrap(password)));
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
