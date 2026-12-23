package com.tomatolive.evaluation;

import java.util.List;

public record EvalActorsResponse(
        List<RiderActor> riders,
        List<ActorToken> restaurants,
        List<ActorToken> customers
) {
    public record RiderActor(String id, String token, int capacity) {
    }

    public record ActorToken(String id, String token) {
    }
}
