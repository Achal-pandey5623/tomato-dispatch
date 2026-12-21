package com.tomato.dispatch.support;

import com.tomato.dispatch.auth.AuthPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/support")
@Tag(name = "AI Support", description = "Grounded AI order support powered by real tool calls")
public class SupportController {

    private final AiSupportService aiSupportService;

    public SupportController(AiSupportService aiSupportService) {
        this.aiSupportService = aiSupportService;
    }

    public record SupportAskRequest(
            String orderId,
            @NotBlank String question
    ) {}

    @PostMapping("/ask")
    @Operation(summary = "Ask 'where is my order?' or 'why is it late?' answered from real tool calls")
    public Map<String, Object> ask(@Valid @RequestBody SupportAskRequest req,
                                   @AuthenticationPrincipal AuthPrincipal principal) {
        return aiSupportService.ask(req.orderId(), req.question(), principal);
    }
}
