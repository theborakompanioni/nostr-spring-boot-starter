package org.tbk.nostr.example.embedded;

import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.util.HtmlUtils;

import java.util.List;
import java.util.stream.Collectors;

@RestController
class GuestbookApi {
    private final Guestbook guestbook;

    GuestbookApi(Guestbook guestbook) {
        this.guestbook = guestbook;
    }

    @GetMapping(path = "/", produces = MediaType.TEXT_HTML_VALUE)
    String home() {
        return guestbook.messages().stream()
                .map(it -> "<li>%s</li>".formatted(HtmlUtils.htmlEscape(it)))
                .collect(Collectors.joining("", "<h1>Guestbook</h1><ul>", "</ul>"));
    }

    @GetMapping("/api/guestbook")
    List<String> messages() {
        return guestbook.messages();
    }

    @PostMapping("/api/guestbook")
    void sign(@RequestBody String message) {
        guestbook.sign(message);
    }
}
