package com.admire.cars.runner.controller;

import com.admire.cars.runner.service.AdsScriptActionService;
import com.admire.cars.runner.service.AdsScriptActionService.ImportItem;
import com.admire.cars.runner.service.AdsScriptActionService.ScriptResult;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 脚本操作队列: /api/script-actions 给后台 (JWT), /api/script/actions 给 Google Ads 脚本 (api_key)
 * Script action queue: /api/script-actions for the admin UI (JWT), /api/script/actions for the Ads script (api_key)
 */
@Slf4j
@RestController
public class ScriptActionController {

    private final AdsScriptActionService service;

    public ScriptActionController(AdsScriptActionService service) {
        this.service = service;
    }

    public record IdsRequest(List<Long> ids) {
    }

    public record ImportRequest(List<ImportItem> items) {
    }

    public record ResultRequest(Boolean preview, List<ScriptResult> results) {
    }

    @GetMapping("/api/script-actions")
    public ResponseEntity<?> list(@RequestParam(required = false) String adsOwner,
                                  @RequestParam(required = false) String status,
                                  HttpServletRequest request) {
        return run("list", () -> service.list(adsOwner, status, userId(request)));
    }

    @PostMapping("/api/script-actions/generate")
    public ResponseEntity<?> generate(@RequestParam(required = false) String adsOwner, HttpServletRequest request) {
        return run("generate", () -> service.generateFromReview(adsOwner, userId(request)));
    }

    @PostMapping("/api/script-actions/import")
    public ResponseEntity<?> importNegatives(@RequestParam(required = false) String adsOwner,
                                             @RequestBody(required = false) ImportRequest body,
                                             HttpServletRequest request) {
        return run("import", () -> service.importNegatives(adsOwner, userId(request), body == null ? List.of() : body.items()));
    }

    @PostMapping("/api/script-actions/approve")
    public ResponseEntity<?> approve(@RequestBody(required = false) IdsRequest body, HttpServletRequest request) {
        return run("approve", () -> Map.of("changed", service.approve(body == null ? List.of() : body.ids(), userId(request))));
    }

    @PostMapping("/api/script-actions/reject")
    public ResponseEntity<?> reject(@RequestBody(required = false) IdsRequest body, HttpServletRequest request) {
        return run("reject", () -> Map.of("changed", service.reject(body == null ? List.of() : body.ids(), userId(request))));
    }

    // ---------- Google Ads 脚本 / Google Ads script ----------

    @GetMapping("/api/script/actions")
    public ResponseEntity<?> scriptActions(@RequestParam(value = "api_key", required = false) String apiKey) {
        return run("script fetch", () -> Map.of("actions", service.approvedForScript(requireKey(apiKey))));
    }

    public record ClaimRequest(List<String> campaigns) {
    }

    @PostMapping("/api/script/actions/claim")
    public ResponseEntity<?> scriptClaim(@RequestParam(value = "api_key", required = false) String apiKey,
                                         @RequestBody(required = false) ClaimRequest body) {
        return run("script claim", () -> Map.of("actions", service.claimForScript(requireKey(apiKey),
                body == null || body.campaigns() == null ? List.of() : body.campaigns())));
    }

    @PostMapping("/api/script/actions/result")
    public ResponseEntity<?> scriptResults(@RequestParam(value = "api_key", required = false) String apiKey,
                                           @RequestBody(required = false) ResultRequest body) {
        return run("script result", () -> service.applyResults(requireKey(apiKey),
                body != null && Boolean.TRUE.equals(body.preview()), body == null ? List.of() : body.results()));
    }

    private static String requireKey(String apiKey) {
        if (!StringUtils.hasText(apiKey)) {
            throw new IllegalArgumentException("api_key is required");
        }
        return apiKey.trim();
    }

    private ResponseEntity<?> run(String action, java.util.function.Supplier<Object> body) {
        try {
            return ResponseEntity.ok(body.get());
        } catch (IllegalArgumentException ex) {
            log.warn("SCRIPT_ACTION_REJECTED action={} reason={}", action, ex.getMessage());
            Map<String, Object> resp = new HashMap<>();
            resp.put("success", false);
            resp.put("message", ex.getMessage());
            return ResponseEntity.badRequest().body(resp);
        } catch (RuntimeException ex) {
            log.error("SCRIPT_ACTION_FAILED action={} error={}", action, ex.toString(), ex);
            Map<String, Object> resp = new HashMap<>();
            resp.put("success", false);
            resp.put("message", action + " failed: " + ex);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(resp);
        }
    }

    private Long userId(HttpServletRequest request) {
        Object uid = request.getAttribute("userId");
        return uid == null ? null : (Long) uid;
    }
}
