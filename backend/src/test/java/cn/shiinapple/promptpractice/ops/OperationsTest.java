package cn.shiinapple.promptpractice.ops;

import cn.shiinapple.promptpractice.problem.ProblemImporter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;

import cn.shiinapple.promptpractice.auth.Accounts;
import cn.shiinapple.promptpractice.maintenance.RunMaintenance;
import cn.shiinapple.promptpractice.practice.PracticeError;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class OperationsTest {
    @Test
    void reportsArgumentErrorsWithoutPrintingRawInput(CapturedOutput output) {
        var accounts = mock(Accounts.class);
        var operations = new Operations(accounts, mock(RunMaintenance.class), mock(BackupFiles.class), mock(ProblemImporter.class));
        String marker = "synthetic-ops-marker";
        doThrow(new IllegalArgumentException(marker)).when(accounts).disable(marker);

        assertEquals(1, operations.execute(new String[] {"backup", marker + (char) 0}));
        assertEquals(1, operations.execute(new String[] {"disable-user", marker}));
        assertEquals(1, operations.execute(new String[] {"unknown", marker}));
        assertTrue(output.getErr().contains("Invalid backup directory path"));
        assertTrue(output.getErr().contains("Invalid argument"));
        assertTrue(output.getErr().contains("Usage: --ops create-user"));
        assertFalse(output.getAll().contains(marker));
    }

    @Test
    void reportsFailedCommandsWithoutPrintingExceptionMessages(CapturedOutput output) throws Exception {
        var accounts = mock(Accounts.class);
        var maintenance = mock(RunMaintenance.class);
        var backups = mock(BackupFiles.class);
        var operations = new Operations(accounts, maintenance, backups, mock(ProblemImporter.class));
        String marker = "synthetic-failure@example.test";
        when(maintenance.sweep()).thenThrow(new PracticeError(503, "TEMPORARILY_UNAVAILABLE"));
        doThrow(new PracticeError(500, marker)).when(accounts).deleteDisabled(marker);
        doThrow(new IllegalStateException(marker)).when(accounts).disable(marker);
        when(backups.backup(Path.of(marker))).thenThrow(new IOException(marker), new SQLException(marker));

        assertEquals(1, operations.execute(new String[] {"maintain"}));
        assertEquals(1, operations.execute(new String[] {"delete-user", marker}));
        assertEquals(1, operations.execute(new String[] {"disable-user", marker}));
        assertEquals(1, operations.execute(new String[] {"backup", marker}));
        assertEquals(1, operations.execute(new String[] {"backup", marker}));
        assertEquals(1, operations.execute(new String[0]));

        assertTrue(output.getErr().contains("TEMPORARILY_UNAVAILABLE"));
        assertTrue(output.getErr().contains("Operation failed: PracticeError"));
        assertTrue(output.getErr().contains("Operation failed: IllegalStateException"));
        assertTrue(output.getErr().contains("Operation failed: IOException"));
        assertTrue(output.getErr().contains("Operation failed: SQLException"));
        assertFalse(output.getAll().contains(marker));
    }

    @Test
    void reportsRestoreFailuresWithoutPrintingRawPaths(@TempDir Path directory, CapturedOutput output)
            throws Exception {
        String marker = "synthetic-restore-marker";
        Path source = directory.resolve(marker);
        Path destination = directory.resolve("new");
        assertEquals(1, Operations.restore(new String[] {"restore", marker}));
        assertEquals(1, Operations.restore(new String[] {"restore", marker + (char) 0, destination.toString()}));
        assertEquals(1, Operations.restore(new String[] {"restore", source.toString(), destination.toString()}));
        Files.writeString(source, "not a database");
        assertEquals(1, Operations.restore(new String[] {"restore", source.toString(), destination.toString()}));

        assertTrue(output.getErr().contains("Usage: --ops restore"));
        assertTrue(output.getErr().contains("Restore failed: InvalidPathException"));
        assertTrue(output.getErr().contains("Restore failed: IOException"));
        assertTrue(output.getErr().contains("Restore failed: SQLiteException"));
        assertFalse(output.getAll().contains(marker));
        assertFalse(Files.exists(destination));
    }
}
