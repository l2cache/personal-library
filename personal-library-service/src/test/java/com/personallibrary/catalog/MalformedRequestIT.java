package com.personallibrary.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

import com.personallibrary.AbstractIntegrationTest;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

/**
 * What a real HTTP client can send that a mock cannot: query strings that are not valid UTF-8 and escapes that are not
 * escapes. The server answers a client error, never a server error, and never an HTML error page.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class MalformedRequestIT extends AbstractIntegrationTest {

    @LocalServerPort
    int port;

    /** A raw HTTP/1.1 exchange, so the request target is sent exactly as written. */
    private record Reply(int statusCode, String headers, String body) {
    }

    private Reply get(String target) throws IOException {
        try (Socket socket = new Socket("localhost", port)) {
            socket.setSoTimeout(10_000);
            socket.getOutputStream().write(("GET " + target + " HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.ISO_8859_1));
            String text = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int split = text.indexOf("\r\n\r\n");
            String head = text.substring(0, split);
            return new Reply(Integer.parseInt(head.split(" ", 3)[1]), head.toLowerCase(), text.substring(split + 4));
        }
    }

    @Test
    void malformedQueryStringsAreClientErrors() throws Exception {
        for (String query : new String[] {"/api/books?q=%FF%FE", "/api/books?q=%C0%AF", "/api/books?q=%ED%A0%80",
                "/api/books?q=%E0%A4", "/api/books?q=%", "/api/books?q=%zz", "/api/books?q=%0", "/api/books?q=a%00b",
                "/api/books?author=%FF", "/api/books?tag=%00", "/api/books?sort=%FF", "/api/books?cursor=%FF%FE",
                "/api/books?limit=%FF", "/api/authors?q=%FF%FE", "/api/tags?q=%FF%FE", "/api/tags?q=%00"}) {
            Reply response = get(query);
            assertThat(response.statusCode()).as(query + " -> " + response.body()).isLessThan(500);
            if (response.statusCode() >= 400) {
                assertThat(response.headers()).as(query).contains("application/problem+json");
                assertThat(response.body()).as(query).contains("\"code\"");
            }
        }
    }

    @Test
    void anInvalidQueryIsAProblemWithACode() throws Exception {
        Reply response = get("/api/books?limit=abc");
        assertThat(response.statusCode()).isEqualTo(400);
        assertThat(response.body()).contains("\"code\"");
        response = get("/api/books?q=%CA%BCea");
        assertThat(response.statusCode()).isEqualTo(200);
    }
}
