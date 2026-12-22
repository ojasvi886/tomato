package com.tomato.live.actors;

import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ActorRepository extends JpaRepository<Actor, UUID> {
}
