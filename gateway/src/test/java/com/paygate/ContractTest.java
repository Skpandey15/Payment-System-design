package com.paygate;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A checker that never complains would look exactly like a checker that works. */
class ContractTest {

    private static final String ORDER = """
            {"id":"ord_1","receipt":"r","amountMinor":5000,"currency":"INR","status":"CREATED",
             "createdAt":"2026-12-14T10:00:00Z"}""";

    @Test
    void aCorrectReplyPasses() {
        assertThat(problems("POST", "/v1/orders", 201, "application/json", ORDER)).isEmpty();
        assertThat(problems("GET", "/v1/orders/ord_1", 404, "application/problem+json",
                "{'type':'about:blank','title':'Not Found','status':404,'code':'not_found'}".replace('\'', '"')))
                .isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "'amountMinor':5000 -> 'amountMinor':'5000'",
            "'amountMinor':5000 -> 'amountMinor':5",
            "'status':'CREATED' -> 'status':'DONE'",
            "'status':'CREATED', -> ",
            "'currency':'INR' -> 'currency':'INR','merchantId':7",
            "2026-12-14T10:00:00Z -> yesterday"})
    void aWrongBodyIsCaught(String change) {
        String[] parts = change.replace('\'', '"').split(" -> ", -1);
        String wrong = ORDER.replace(parts[0], parts[1]);
        assertThat(wrong).isNotEqualTo(ORDER);

        assertThat(problems("POST", "/v1/orders", 201, "application/json", wrong)).isNotEmpty();
    }

    @Test
    void aWrongStatusOrContentTypeIsCaught() {
        assertThat(problems("POST", "/v1/orders", 202, "application/json", ORDER)).isNotEmpty();
        assertThat(problems("POST", "/v1/orders", 201, "text/plain", ORDER)).isNotEmpty();
        assertThat(problems("GET", "/v1/nothing", 200, "application/json", ORDER)).isNotEmpty();
    }

    private static List<String> problems(String method, String path, int status, String type, String body) {
        JsonNode json = JsonMapper.builder().build().readTree(body);
        return Contract.problems(method, path, status, type, json);
    }
}
