package cn.shiinapple.promptpractice.admin;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import cn.shiinapple.promptpractice.judge.JudgeService;
import cn.shiinapple.promptpractice.practice.PracticeError;
import cn.shiinapple.promptpractice.problem.FixtureCheck;
import cn.shiinapple.promptpractice.problem.ProblemImporter;
import cn.shiinapple.promptpractice.problem.ProblemPackages;
import cn.shiinapple.promptpractice.problem.ProblemPackages.ProblemPack;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

import static cn.shiinapple.promptpractice.practice.ApiInput.fields;
import static cn.shiinapple.promptpractice.practice.ApiInput.integer;
import static cn.shiinapple.promptpractice.practice.ApiInput.read;
import static cn.shiinapple.promptpractice.practice.ApiInput.string;

/**
 * Admin API (plan P7): edit a problem's next version as a draft, check it (lint plus fixtures through the
 * judge), publish it as an immutable version, and export a version's files for {@code content/problems}.
 * Adding or revising a problem needs no code change or redeploy.
 */
@RestController
class AdminController {
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final int MAX_FILE_BYTES = 256 * 1024;
    private static final int MAX_FILES = 128;

    private final AdminAccess access;
    private final ProblemDrafts drafts;
    private final ProblemImporter importer;
    private final JudgeService judge;

    AdminController(AdminAccess access, ProblemDrafts drafts, ProblemImporter importer, JudgeService judge) {
        this.access = access;
        this.drafts = drafts;
        this.importer = importer;
        this.judge = judge;
    }

    @GetMapping("/api/admin/problems")
    Map<String, ?> problems(HttpServletRequest request) {
        access.require(request);
        return Map.of("items", drafts.list());
    }

    @GetMapping("/api/admin/problems/{id}/draft")
    ProblemDrafts.Draft draft(HttpServletRequest request, @PathVariable String id) {
        access.require(request);
        return drafts.readOrStart(problemId(id));
    }

    @PutMapping(path = "/api/admin/problems/{id}/draft", consumes = MediaType.APPLICATION_JSON_VALUE)
    ProblemDrafts.Draft save(HttpServletRequest request, @PathVariable String id) throws IOException {
        access.require(request);
        JsonNode body = read(request, MAX_BODY_BYTES);
        fields(body, Set.of("files", "revision"));
        return drafts.save(problemId(id), files(body.path("files")), integer(body.path("revision"), 0, Integer.MAX_VALUE));
    }

    @DeleteMapping("/api/admin/problems/{id}/draft")
    ResponseEntity<Void> discard(HttpServletRequest request, @PathVariable String id) {
        access.require(request);
        drafts.delete(problemId(id));
        return ResponseEntity.noContent().build();
    }

    /** Checks unsaved files so editors get feedback before saving. Never writes. */
    @PostMapping(path = "/api/admin/problems/{id}/draft/check", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> check(HttpServletRequest request, @PathVariable String id) throws IOException {
        access.require(request);
        String problemId = problemId(id);
        JsonNode body = read(request, MAX_BODY_BYTES);
        fields(body, Set.of("files"));
        return report(problemId, drafts.latestVersion(problemId) + 1, files(body.path("files"))).body();
    }

    /** Publishes the saved draft at {@code revision}; refuses unless lint and every fixture pass. */
    @PostMapping(path = "/api/admin/problems/{id}/draft/publish", consumes = MediaType.APPLICATION_JSON_VALUE)
    Map<String, Object> publish(HttpServletRequest request, @PathVariable String id) throws IOException {
        access.require(request);
        String problemId = problemId(id);
        JsonNode body = read(request, MAX_BODY_BYTES);
        fields(body, Set.of("revision"));
        int revision = integer(body.path("revision"), 1, Integer.MAX_VALUE);
        var draft = drafts.read(problemId).orElseThrow(() -> new PracticeError(404, "RESOURCE_NOT_FOUND"));
        if (draft.revision() != revision) throw new PracticeError(409, "DRAFT_REVISION_CONFLICT");
        int version = drafts.latestVersion(problemId) + 1;
        var report = report(problemId, version, draft.files());
        if (report.pack() == null) throw new PracticeError(422, "INVALID_PROBLEM", Map.of("report", report.body()));
        importer.publish(report.pack(), ProblemDrafts.serialize(draft.files()), () -> {
            if (drafts.read(problemId).map(ProblemDrafts.Draft::revision).orElse(-1) != revision) {
                throw new PracticeError(409, "DRAFT_REVISION_CONFLICT");
            }
            drafts.delete(problemId);
        });
        return Map.of("problemId", problemId, "version", version);
    }

    /** Files of a published version, byte for byte, with the hash to record in {@code hashes.json}. */
    @GetMapping("/api/admin/problems/{id}/versions/{version}")
    Map<String, Object> export(HttpServletRequest request, @PathVariable String id, @PathVariable int version) {
        access.require(request);
        String problemId = problemId(id);
        if (version < 1 || version > drafts.latestVersion(problemId)) throw new PracticeError(404, "RESOURCE_NOT_FOUND");
        var files = drafts.filesOf(problemId, version);
        return Map.of("problemId", problemId, "version", version, "files", files,
                "contentHash", ProblemPackages.fromFiles(problemId, version, files).contentHash());
    }

    private record Report(ProblemPack pack, Map<String, Object> body) {
    }

    // Lint first; only a package that lints can run its fixtures. pack is null when anything fails.
    private Report report(String problemId, int version, Map<String, String> files) {
        var body = new LinkedHashMap<String, Object>();
        body.put("version", version);
        ProblemPack pack;
        try {
            pack = ProblemPackages.fromFiles(problemId, version, files);
        } catch (IllegalArgumentException error) {
            body.put("ok", false);
            body.put("error", describe(error));
            body.put("fixtures", List.of());
            return new Report(null, body);
        }
        var outcomes = FixtureCheck.run(judge, pack);
        boolean ok = outcomes.stream().allMatch(FixtureCheck.Outcome::ok) && FixtureCheck.covers(outcomes);
        body.put("ok", ok);
        body.put("error", ok ? null : FixtureCheck.covers(outcomes)
                ? "Fixtures do not match the judge" : "Needs at least one passing and one failing fixture");
        body.put("fixtures", outcomes);
        return new Report(ok ? pack : null, body);
    }

    private static String describe(Throwable error) {
        var message = new StringBuilder(error.getMessage());
        for (var cause = error.getCause(); cause != null; cause = cause.getCause()) {
            if (cause.getMessage() != null) message.append(": ").append(cause.getMessage().lines().findFirst().orElse(""));
        }
        return message.length() > 500 ? message.substring(0, 500) : message.toString();
    }

    private static String problemId(String id) {
        if (id == null || !id.matches("[0-9]{3}")) throw new PracticeError(404, "RESOURCE_NOT_FOUND");
        return id;
    }

    private static Map<String, String> files(JsonNode node) {
        if (!node.isObject() || node.size() == 0 || node.size() > MAX_FILES) throw new PracticeError(400, "INVALID_REQUEST");
        var files = new TreeMap<String, String>();
        for (var entry : node.properties()) {
            if (!entry.getKey().matches("[a-z0-9_-]+(/[a-zA-Z0-9_-]+)*\\.json")) throw new PracticeError(400, "INVALID_REQUEST");
            files.put(entry.getKey(), string(entry.getValue(), MAX_FILE_BYTES));
        }
        return files;
    }
}
