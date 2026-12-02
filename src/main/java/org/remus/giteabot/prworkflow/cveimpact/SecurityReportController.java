package org.remus.giteabot.prworkflow.cveimpact;

import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.remus.giteabot.prworkflow.cveimpact.model.ReportIntakeResult;
import org.remus.giteabot.prworkflow.entity.PrWorkflowRun;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Upload endpoint of the {@code cve-impact} CI job (#619).
 *
 * <pre>
 * POST /api/workflow-report/{runId}/{secret}?role=base|head[&amp;basePath=/tmp/head]
 * Content-Type: application/sarif+json | application/vnd.cyclonedx+json | application/json
 * X-AI-Bot-Signature: sha256=&lt;hex&gt;        (optional, HMAC of the body with the run's callback secret)
 * </pre>
 *
 * <p>Responses: {@code 202 {"scanId": …, "findings": n}} for a new report, {@code 200} for the same
 * report again, {@code 401} for a wrong secret or signature, {@code 409} for a terminal run or a
 * different report for the same role, {@code 413} above the size limit, {@code 400} for an unknown
 * role or an unreadable report. The body is read raw (never through a message converter) and
 * bounded before anything parses it.</p>
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class SecurityReportController {

    public static final String SIGNATURE_HEADER = "X-AI-Bot-Signature";

    private final CveReportIntakeService intakeService;

    @PostMapping(value = "/workflow-report/{runId}/{secret}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> upload(@PathVariable Long runId,
                                                      @PathVariable String secret,
                                                      @RequestParam(value = "role", required = false) String role,
                                                      @RequestParam(value = "basePath", required = false) String basePath,
                                                      @RequestHeader(value = SIGNATURE_HEADER, required = false) String signature,
                                                      HttpServletRequest request) throws IOException {
        Optional<PrWorkflowRun> run = intakeService.authenticate(runId, secret);
        if (run.isEmpty()) {
            return respond(ReportIntakeResult.of(ReportIntakeResult.Status.UNAUTHORIZED, "Unauthorized"));
        }
        long limit = intakeService.maxReportBytes(run.get());
        long declared = request.getContentLengthLong();
        if (declared > limit) {
            return respond(tooLarge(limit));
        }
        byte[] body = readBounded(request.getInputStream(), limit);
        if (body == null) {
            return respond(tooLarge(limit));
        }
        ReportIntakeResult result = intakeService.accept(run.get(), role, signature, body, basePath);
        log.info("CVE report upload for run id={} role={} -> {}", runId, role, result.status());
        return respond(result);
    }

    /** The whole stream, or {@code null} when it is longer than {@code limit} bytes. */
    static byte[] readBounded(InputStream in, long limit) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[64 * 1024];
        long total = 0;
        int read;
        while ((read = in.read(buffer)) != -1) {
            total += read;
            if (total > limit) {
                return null;
            }
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }

    private static ReportIntakeResult tooLarge(long limit) {
        return ReportIntakeResult.of(ReportIntakeResult.Status.TOO_LARGE,
                "Report exceeds the limit of " + limit + " bytes");
    }

    private static ResponseEntity<Map<String, Object>> respond(ReportIntakeResult result) {
        Map<String, Object> body = new LinkedHashMap<>();
        HttpStatus status = switch (result.status()) {
            case ACCEPTED -> HttpStatus.ACCEPTED;
            case ALREADY_RECEIVED -> HttpStatus.OK;
            case UNAUTHORIZED -> HttpStatus.UNAUTHORIZED;
            case CONFLICT -> HttpStatus.CONFLICT;
            case TOO_LARGE -> HttpStatus.CONTENT_TOO_LARGE;
            case BAD_REQUEST -> HttpStatus.BAD_REQUEST;
        };
        if (result.scanId() != null) {
            body.put("scanId", result.scanId());
            body.put("findings", result.findings());
        }
        if (result.message() != null) {
            body.put("error", result.message());
        }
        return ResponseEntity.status(status).body(body);
    }
}
