package com.clingrove.dev.echo;

import com.clingrove.platform.core.api.CenterId;
import com.clingrove.platform.core.logging.LogFields;
import com.clingrove.platform.core.tenant.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.MDC;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Echoes the TenantContext that clingrove-platform-http built from the token. Never echoes the
 * token or any request header; only whether X-Clingrove-Org-Id was present.
 */
@RestController
@RequestMapping("/api/v1/echo")
class EchoController {

    static final String ORG_HEADER = "X-Clingrove-Org-Id";

    @GetMapping("/me")
    Map<String, Object> me(HttpServletRequest request) {
        return context(request);
    }

    @GetMapping("/doctor-only")
    @PreAuthorize("hasRole('DOCTOR')")
    Map<String, Object> doctorOnly(HttpServletRequest request) {
        return context(request);
    }

    @PostMapping(path = "/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    Map<String, Long> upload(@RequestPart("file") MultipartFile file) throws IOException {
        long bytes;
        try (var in = file.getInputStream()) {
            bytes = in.transferTo(java.io.OutputStream.nullOutputStream());
        }
        return Map.of("bytes", bytes);
    }

    @GetMapping("/slow")
    Map<String, Long> slow(@RequestParam("ms") @Min(0) @Max(70_000) long ms) throws InterruptedException {
        Thread.sleep(ms);
        return Map.of("waitedMs", ms);
    }

    private static Map<String, Object> context(HttpServletRequest request) {
        TenantContext ctx = TenantContext.current();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("contextType", ctx.type().name());
        body.put("orgId", ctx.orgId() == null ? null : ctx.orgId().toString());
        body.put("userId", ctx.userId() == null ? null : ctx.userId().toString());
        body.put("roles", ctx.roles().stream().sorted().toList());
        List<String> centers = ctx.centerIds().stream().map(CenterId::toString).sorted().toList();
        body.put("centerIds", centers);
        body.put("allCenters", ctx.allCenters());
        body.put("locale", ctx.locale() == null ? null : ctx.locale().toLanguageTag());
        body.put("correlationId", MDC.get(LogFields.CORRELATION_ID));
        body.put("orgHeaderSeen", request.getHeader(ORG_HEADER) != null);
        return body;
    }
}
