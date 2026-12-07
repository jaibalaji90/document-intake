package io.github.jaibalaji90.intake;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@ConditionalOnWebApplication
@RequestMapping(path = "/api/jobs", produces = MediaType.APPLICATION_JSON_VALUE)
class DocumentApi {
    static final int MAX_BYTES = 64 * 1024;
    private static final Pattern KEY = Pattern.compile("[A-Za-z0-9._-]{1,100}");

    private final IntakeService intake;
    private final JobStore store;

    DocumentApi(IntakeService intake, JobStore store) {
        this.intake = intake;
        this.store = store;
    }

    @PostMapping(consumes = MediaType.TEXT_PLAIN_VALUE)
    ResponseEntity<DocumentJob> submit(
            @RequestHeader("Idempotency-Key") String key, HttpServletRequest request
    ) throws IOException {
        if (!KEY.matcher(key).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Idempotency-Key");
        }

        var charset = MediaType.parseMediaType(request.getContentType()).getCharset();
        if (charset != null && !charset.equals(StandardCharsets.UTF_8)) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Use UTF-8 text");
        }

        byte[] payload = request.getInputStream().readNBytes(MAX_BYTES + 1);
        validate(payload);

        IntakeService.Submission submission;
        try {
            submission = intake.submit(key, payload);
        } catch (IntakeService.IdempotencyConflict exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Idempotency-Key was already used for other bytes");
        }

        return ResponseEntity.status(submission.created() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .location(URI.create("/api/jobs/" + submission.job().id()))
                .cacheControl(CacheControl.noStore())
                .body(submission.job());
    }

    @GetMapping("/{id}")
    ResponseEntity<DocumentJob> find(@PathVariable UUID id) {
        return store.find(id)
                .map(job -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(job))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Job does not exist"));
    }

    private static void validate(byte[] payload) {
        if (payload.length > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "Document exceeds 65536 bytes");
        }
        if (payload.length == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Document is empty");
        }
        try {
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(payload));
        } catch (CharacterCodingException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Document contains invalid UTF-8");
        }
    }
}
