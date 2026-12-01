package cn.shiinapple.promptpractice.problem;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;

import cn.shiinapple.promptpractice.practice.ApiInput;
import cn.shiinapple.promptpractice.practice.PracticeError;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.TransactionException;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteDataSource;
import org.sqlite.SQLiteOpenMode;
import tools.jackson.databind.json.JsonMapper;

public final class PresentationCommand {
    private PresentationCommand() {}

    public static int execute(String[] args, PrintStream out, PrintStream err) {
        if (args.length != 5) {
            err.println("Usage: --problem-presentation <database> <problemId> <version> <locale> <json-file>");
            return 2;
        }
        try {
            String locale = ApiInput.requireLocale(args[3]);
            var config = new SQLiteConfig();
            config.resetOpenMode(SQLiteOpenMode.CREATE);
            config.enforceForeignKeys(true);
            config.setBusyTimeout(1000);
            var database = new SQLiteDataSource(config);
            database.setUrl("jdbc:sqlite:" + Path.of(args[0]).toAbsolutePath().normalize().toUri().toASCIIString());
            var jdbc = JdbcClient.create(database);
            // Problems are read from the same database the presentation is written to.
            var pack = new ProblemCatalog(jdbc).readPublished(args[1], ApiInput.problemVersion(args[2])).pack();
            PresentationUpdate update;
            try (var input = Files.newInputStream(Path.of(args[4]))) {
                update = PresentationUpdate.read(input, pack);
            }
            var store = new ProblemPresentation(jdbc, new JdbcTransactionManager(database));
            var summary = store.update(pack, locale, update, System.getProperty("user.name", "cli"), "cli");
            out.println(JsonMapper.builder().build().writeValueAsString(summary));
            return 0;
        } catch (PracticeError invalid) {
            err.println(invalid.getMessage());
        } catch (ProblemPackages.UnknownProblem unknown) {
            err.println("RESOURCE_NOT_FOUND");
        } catch (IOException | IllegalArgumentException invalidFile) {
            err.println("INVALID_INPUT_FILE");
        } catch (DataAccessException | TransactionException databaseError) {
            err.println("DATABASE_UPDATE_FAILED");
            return 1;
        }
        return 2;
    }
}
