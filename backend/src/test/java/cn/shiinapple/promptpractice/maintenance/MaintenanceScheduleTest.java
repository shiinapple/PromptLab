package cn.shiinapple.promptpractice.maintenance;

import cn.shiinapple.promptpractice.auth.Sessions;
import cn.shiinapple.promptpractice.practice.PracticeError;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class MaintenanceScheduleTest {
    @Test
    void logsSafeDiagnosticsForScheduledFailures(CapturedOutput output) {
        var runs = mock(RunMaintenance.class);
        var sessions = mock(Sessions.class);
        var schedule = new MaintenanceSchedule(runs, sessions);
        String marker = "synthetic-maintenance-marker";
        when(runs.sweep()).thenThrow(new PracticeError(503, "TEMPORARILY_UNAVAILABLE"))
                .thenReturn(new RunMaintenance.Result(1, 0))
                .thenThrow(new IllegalStateException(marker));
        doThrow(new IllegalStateException(marker)).doNothing().when(sessions).revokeInactive();

        schedule.maintain();
        schedule.maintain();
        schedule.maintain();
        schedule.revokeSessions();
        schedule.revokeSessions();

        verify(runs, times(3)).sweep();
        verify(sessions, times(2)).revokeInactive();

        assertTrue(output.getAll().contains("Run maintenance will retry after SQLite is busy"));
        assertTrue(output.getAll().contains("Run maintenance failed, type=IllegalStateException"));
        assertTrue(output.getAll().contains("Session recheck failed, type=IllegalStateException"));
        assertFalse(output.getAll().contains(marker));
    }
}
