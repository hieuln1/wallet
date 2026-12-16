// nexxo-fp: fd50e0e1
package app.wallet.ledger;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import app.wallet.common.CurrentUser;
import app.wallet.support.TestUsers;
import app.wallet.support.TestUsers.TestUser;
import app.wallet.support.WalletTest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@WalletTest
@AutoConfigureMockMvc
abstract class LedgerTestBase {
    static final UUID SYSTEM = UUID.fromString("00000000-0000-0000-0000-000000000001");

    record Response(int status, JsonNode body) {
        String errorCode() {
            return body.path("error").path("code").asString();
        }
    }

    @Autowired MockMvc mvc;
    @Autowired JsonMapper json;
    @Autowired JdbcClient jdbc;
    @Autowired TestUsers users;

    TestUser user() {
        return users.create("u" + UUID.randomUUID().toString().replace("-", "").substring(0, 15));
    }

    private static RequestPostProcessor as(TestUser user) {
        var principal = new CurrentUser(user.id(), user.handle());
        return authentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    Response call(TestUser user, String path, Object... vars) throws Exception {
        return read(mvc.perform(get(path, vars).with(as(user))).andReturn().getResponse());
    }

    Response send(TestUser user, String key, Map<String, ?> body) throws Exception {
        var request = post("/api/transfers")
                .with(as(user))
                .with(csrf())
                .header("Origin", "http://localhost:8080")
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        return read(mvc.perform(request).andReturn().getResponse());
    }

    private Response read(org.springframework.mock.web.MockHttpServletResponse response) throws Exception {
        String text = response.getContentAsString();
        return new Response(response.getStatus(), json.readTree(text.isEmpty() ? "{}" : text));
    }

    static Map<String, Object> body(String to, String amount) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("to", to);
        body.put("amount", amount);
        return body;
    }

    static String key() {
        return UUID.randomUUID().toString();
    }

    long balance(TestUser user) {
        return jdbc.sql("SELECT balance FROM accounts WHERE user_id = ?").param(user.id()).query(Long.class).single();
    }

    long transfersSentBy(TestUser user) {
        return jdbc.sql("SELECT count(*) FROM transfers WHERE initiator_id = ? AND kind = 'transfer'")
                .param(user.id())
                .query(Long.class)
                .single();
    }
}
