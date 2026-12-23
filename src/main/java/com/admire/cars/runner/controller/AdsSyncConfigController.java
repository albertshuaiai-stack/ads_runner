package com.admire.cars.runner.controller;

import com.admire.cars.runner.service.AdsSyncConfigService;
import com.admire.cars.runner.service.AdsSyncConfigService.SyncResultItem;
import com.admire.cars.runner.service.BonusRiskConfig;
import com.admire.cars.runner.service.BonusRiskService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 广告组同步: /api/ads-sync 给后台/流水线 (JWT), /api/script/ads-sync 给手动 Ad Sync 脚本 (api_key)
 * Ad sync: /api/ads-sync for admin/pipeline (JWT), /api/script/ads-sync for the manual Ad Sync script (api_key)
 */
@Slf4j
@RestController
public class AdsSyncConfigController {

    private final AdsSyncConfigService service;
    private final BonusRiskService riskService;

    public AdsSyncConfigController(AdsSyncConfigService service, BonusRiskService riskService) {
        this.service = service;
        this.riskService = riskService;
    }

    public record ImportRequest(String generatedAt, List<Map<String, Object>> campaigns) {
    }

    public record FetchRequest(List<String> campaigns, BonusRiskService.Snapshot risk) {
    }

    public record ResultRequest(Boolean preview, List<SyncResultItem> results) {
    }

    @GetMapping("/api/ads-sync")
    public ResponseEntity<?> list(@RequestParam(required = false) String adsOwner, HttpServletRequest request) {
        return run("list", () -> service.list(adsOwner, userId(request)));
    }

    @PostMapping("/api/ads-sync/import")
    public ResponseEntity<?> importConfigs(@RequestParam(required = false) String adsOwner,
                                           @RequestBody(required = false) ImportRequest body,
                                           HttpServletRequest request) {
        return run("import", () -> service.importConfigs(adsOwner, userId(request),
                body == null ? null : body.generatedAt(),
                body == null || body.campaigns() == null ? List.of() : body.campaigns()));
    }

    @PostMapping("/api/script/ads-sync/fetch")
    public ResponseEntity<?> scriptFetch(@RequestParam(value = "api_key", required = false) String apiKey,
                                         @RequestBody(required = false) FetchRequest body) {
        return run("script fetch", () -> service.fetchForScript(requireKey(apiKey),
                body == null || body.campaigns() == null ? List.of() : body.campaigns(),
                body == null ? null : body.risk()));
    }

    @GetMapping("/api/ads-sync/risk/config")
    public ResponseEntity<?> getRiskConfig(@RequestParam(required = false) String adsOwner, HttpServletRequest request) {
        return run("risk config", () -> riskService.getConfig(adsOwner, userId(request)));
    }

    @PutMapping("/api/ads-sync/risk/config")
    public ResponseEntity<?> saveRiskConfig(@RequestParam(required = false) String adsOwner,
                                            @RequestBody BonusRiskConfig.Config body, HttpServletRequest request) {
        return run("save risk config", () -> riskService.saveConfig(adsOwner, userId(request), body));
    }

    @GetMapping("/api/ads-sync/risk")
    public ResponseEntity<?> risk(@RequestParam(required = false) String adsOwner, HttpServletRequest request) {
        return run("risk", () -> service.riskHolds(adsOwner, userId(request)));
    }

    public record ReviewRequest(String scope, long changedMs, boolean permissionConfirmed) {}

    @PostMapping("/api/ads-sync/risk/review")
    public ResponseEntity<?> review(@RequestParam(required = false) String adsOwner,
                                    @RequestBody ReviewRequest body, HttpServletRequest request) {
        return run("review", () -> {
            if (!body.permissionConfirmed() || !StringUtils.hasText(body.scope())) {
                throw new IllegalArgumentException("scope and permission confirmation required");
            }
            return service.reviewHold(adsOwner, userId(request), body.scope(), body.changedMs());
        });
    }

    @PostMapping("/api/script/ads-sync/result")
    public ResponseEntity<?> scriptResult(@RequestParam(value = "api_key", required = false) String apiKey,
                                          @RequestBody(required = false) ResultRequest body) {
        return run("script result", () -> service.applyResults(requireKey(apiKey),
                body != null && Boolean.TRUE.equals(body.preview()),
                body == null || body.results() == null ? List.of() : body.results()));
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
            log.warn("ADS_SYNC_REJECTED action={} reason={}", action, ex.getMessage());
            Map<String, Object> resp = new HashMap<>();
            resp.put("success", false);
            resp.put("message", ex.getMessage());
            return ResponseEntity.badRequest().body(resp);
        } catch (RuntimeException ex) {
            log.error("ADS_SYNC_FAILED action={} error={}", action, ex.toString(), ex);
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
