package com.tomato.live.actors;

import com.tomato.live.actors.EvalActorsDtos.CreateRequest;
import com.tomato.live.actors.EvalActorsDtos.CreateResponse;
import jakarta.validation.Valid;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import io.swagger.v3.oas.annotations.Operation;

@RestController
@RequestMapping("/api/eval/actors")
@ConditionalOnProperty(name = "app.eval-actors-enabled", havingValue = "true")
public class EvalActorsController {

    private final EvalActorsService evalActorsService;

    public EvalActorsController(EvalActorsService evalActorsService) {
        this.evalActorsService = evalActorsService;
    }

    @PostMapping
    @Operation(summary = "Create evaluator actors", description = "Unauthenticated fixture endpoint available only when "
            + "EVAL_ACTORS_ENABLED=true. Request uses rider_capacity; rider responses expose capacity.")
    @ResponseStatus(HttpStatus.CREATED)
    public CreateResponse createActors(@Valid @RequestBody CreateRequest request) {
        return evalActorsService.createActors(request);
    }
}
