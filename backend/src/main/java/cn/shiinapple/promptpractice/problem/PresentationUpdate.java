package cn.shiinapple.promptpractice.problem;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

import cn.shiinapple.promptpractice.practice.ApiInput;
import cn.shiinapple.promptpractice.practice.MessageAssembler;
import cn.shiinapple.promptpractice.practice.PracticeError;
import tools.jackson.databind.JsonNode;

record PresentationUpdate(String title, String description, JsonNode i18n, JsonNode defaultSlots,
                          List<String> fields) {
    private static final Set<String> FIELDS = Set.of("title", "description", "i18n", "defaultSlots");
    private static final Set<String> I18N_FIELDS = Set.of("hint");

    static PresentationUpdate read(InputStream input, ProblemPackages.ProblemPack pack) throws IOException {
        var body = ApiInput.read(input, ApiInput.MAX_SLOT_REQUEST_BYTES, 400);
        ApiInput.fields(body, FIELDS);
        if (body.isEmpty()) throw new PracticeError(400, "INVALID_REQUEST");

        var names = new ArrayList<String>();
        String title = text(body, "title", names);
        String description = text(body, "description", names);
        JsonNode i18n = body.get("i18n");
        if (i18n != null) {
            ApiInput.fields(i18n, I18N_FIELDS);
            if (i18n.isEmpty()) throw new PracticeError(400, "INVALID_REQUEST");
            for (var entry : i18n.properties()) {
                text(entry.getValue());
                names.add("i18n." + entry.getKey());
            }
        }

        JsonNode defaults = body.get("defaultSlots");
        if (defaults != null) {
            ApiInput.fields(defaults, Set.copyOf(pack.problem().path("slots").propertyNames()));
            if (defaults.size() != pack.problem().path("slots").size()) {
                throw new PracticeError(400, "INVALID_SLOT");
            }
            var templates = new TreeMap<String, String>();
            for (var entry : defaults.properties()) {
                templates.put(entry.getKey(), text(entry.getValue()));
                names.add("defaultSlots." + entry.getKey());
            }
            // Check the same variable and escaping rules used when a learner starts a run.
            try {
                for (var item : pack.cases()) {
                    MessageAssembler.assemble(pack.problem(), templates, item.variables());
                }
            } catch (IllegalArgumentException invalidTemplate) {
                throw new PracticeError(400, "INVALID_SLOT");
            }
        }
        names.sort(String::compareTo);
        return new PresentationUpdate(title, description, i18n, defaults, List.copyOf(names));
    }

    private static String text(JsonNode body, String field, List<String> names) {
        if (!body.has(field)) return null;
        names.add(field);
        return text(body.path(field));
    }

    private static String text(JsonNode node) {
        return ApiInput.string(node, ApiInput.MAX_SLOT_BYTES, 400);
    }
}
