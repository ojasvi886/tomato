package com.tomato.live.actors;

import com.tomato.live.auth.JwtTokenService;
import com.tomato.live.actors.EvalActorsDtos.ActorToken;
import com.tomato.live.actors.EvalActorsDtos.CreateRequest;
import com.tomato.live.actors.EvalActorsDtos.CreateResponse;
import com.tomato.live.actors.EvalActorsDtos.RiderToken;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EvalActorsService {

    private final ActorRepository actorRepository;
    private final JwtTokenService jwtTokenService;

    public EvalActorsService(ActorRepository actorRepository, JwtTokenService jwtTokenService) {
        this.actorRepository = actorRepository;
        this.jwtTokenService = jwtTokenService;
    }

    @Transactional
    public CreateResponse createActors(CreateRequest request) {
        List<Actor> riders = actorRepository.saveAll(java.util.stream.IntStream.range(0, request.riders())
                .mapToObj(index -> Actor.rider(request.riderCapacity(), request.near().lat(),
                        request.near().lng(), Instant.now()))
                .toList());
        List<Actor> restaurants = actorRepository.saveAll(java.util.stream.IntStream.range(0, request.restaurants())
                .mapToObj(index -> Actor.restaurant(request.near().lat(), request.near().lng()))
                .toList());
        List<Actor> customers = actorRepository.saveAll(java.util.stream.IntStream.range(0, request.customers())
                .mapToObj(index -> Actor.customer())
                .toList());

        return new CreateResponse(
                riders.stream().map(actor -> new RiderToken(actor.getId(),
                        jwtTokenService.issueToken(actor.getId(), Actor.RIDER), actor.getCapacity())).toList(),
                restaurants.stream().map(actor -> new ActorToken(actor.getId(),
                        jwtTokenService.issueToken(actor.getId(), Actor.RESTAURANT))).toList(),
                customers.stream().map(actor -> new ActorToken(actor.getId(),
                        jwtTokenService.issueToken(actor.getId(), Actor.CUSTOMER))).toList());
    }
}
