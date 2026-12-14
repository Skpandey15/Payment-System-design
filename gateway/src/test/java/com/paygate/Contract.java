package com.paygate;

import com.networknt.schema.SchemaLocation;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SchemaRegistryConfig;
import com.networknt.schema.dialect.Dialects;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * Holds a reply up against api/openapi.yaml: is this status listed for this call, is the
 * content type right, does the body fit the schema, and does it carry no extra field?
 */
final class Contract {

    private static final String ID = "https://paygate.test/openapi.yaml";
    private static final String PROBLEM = "#/components/schemas/Problem";
    private static final JsonNode DOCUMENT;
    private static final SchemaRegistry SCHEMAS;

    static {
        try {
            String yaml = Files.readString(Path.of("..", "api", "openapi.yaml"));
            DOCUMENT = YAMLMapper.builder().build().readTree(yaml);
            SCHEMAS = SchemaRegistry.withDialect(Dialects.getOpenApi31(), registry -> registry
                    .schemas(Map.of(ID, yaml))
                    .schemaRegistryConfig(SchemaRegistryConfig.builder().formatAssertionsEnabled(true).build()));
        } catch (IOException e) {
            throw new IllegalStateException("cannot read api/openapi.yaml", e);
        }
    }

    private Contract() {
    }

    static void check(String method, String path, int status, String contentType, JsonNode body) {
        List<String> problems = problems(method, path, status, contentType, body);
        if (!problems.isEmpty()) {
            throw new AssertionError("%s %s -> %d does not match openapi.yaml: %s; body %s"
                    .formatted(method, path, status, problems, body));
        }
    }

    static List<String> problems(String method, String path, int status, String contentType, JsonNode body) {
        var template = DOCUMENT.path("paths").propertyNames().stream()
                .filter(candidate -> matches(candidate, path))
                .findFirst();
        if (template.isEmpty()) {
            // a path the contract does not know may only refuse, in the usual shape
            return status < 400 ? List.of("this path is not in the contract")
                    : body(PROBLEM, "application/problem+json", contentType, body);
        }
        String pointer = "#/paths/" + segment(template.get()) + "/" + method.toLowerCase(Locale.ROOT)
                + "/responses/" + status;
        JsonNode response = at(pointer);
        if (response.isMissingNode()) {
            return List.of("status " + status + " is not listed for this call");
        }
        if (response.has("$ref")) {
            pointer = response.path("$ref").asString();
            response = at(pointer);
        }
        String mediaType = response.path("content").propertyNames().iterator().next();
        return body(pointer + "/content/" + segment(mediaType) + "/schema", mediaType, contentType, body);
    }

    private static List<String> body(String schema, String mediaType, String contentType, JsonNode body) {
        var problems = new ArrayList<String>();
        if (!contentType.startsWith(mediaType)) {
            problems.add("content type is " + contentType + ", not " + mediaType);
        }
        SCHEMAS.getSchema(SchemaLocation.of(ID + schema)).validate(body)
                .forEach(error -> problems.add(error.toString()));
        undeclared(at(schema), body, "", problems);
        return problems;
    }

    /** JSON Schema lets extra fields pass. We do not: the contract is the whole answer. */
    private static void undeclared(JsonNode schema, JsonNode value, String where, List<String> problems) {
        if (schema.has("$ref")) {
            schema = at(schema.path("$ref").asString());
        }
        if (value.isObject() && schema.has("properties")) {
            for (String field : value.propertyNames()) {
                if (schema.path("properties").has(field)) {
                    undeclared(schema.path("properties").path(field), value.path(field), where + "/" + field, problems);
                } else {
                    problems.add("field " + where + "/" + field + " is not in the contract");
                }
            }
        }
        if (value.isArray() && schema.has("items")) {
            for (JsonNode item : value) {
                undeclared(schema.path("items"), item, where + "[]", problems);
            }
        }
    }

    private static boolean matches(String template, String path) {
        var pattern = new StringBuilder();
        for (String part : template.split("/", -1)) {
            pattern.append('/').append(part.startsWith("{") ? "[^/]+" : Pattern.quote(part));
        }
        return path.matches(pattern.substring(1));
    }

    private static JsonNode at(String pointer) {
        return DOCUMENT.at(pointer.substring(1).replace("%7B", "{").replace("%7D", "}"));
    }

    /** One part of a JSON pointer, written so that it may also stand in a URL. */
    private static String segment(String text) {
        return text.replace("~", "~0").replace("/", "~1").replace("{", "%7B").replace("}", "%7D");
    }
}
