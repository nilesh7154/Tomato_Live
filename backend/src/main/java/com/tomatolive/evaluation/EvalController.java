package com.tomatolive.evaluation;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/eval")
@Tag(name = "Evaluation", description = "Automated evaluator actor provisioning hook")
public class EvalController {

    private final EvalService evalService;

    public EvalController(EvalService evalService) {
        this.evalService = evalService;
    }

    @PostMapping("/actors")
    @Operation(summary = "Provision riders, restaurants, and customers with valid JWTs (requires EVAL_ENABLED=true)")
    public ResponseEntity<EvalActorsResponse> createActors(@Valid @RequestBody EvalActorsRequest request) {
        return ResponseEntity.ok(evalService.provisionActors(request));
    }
}
