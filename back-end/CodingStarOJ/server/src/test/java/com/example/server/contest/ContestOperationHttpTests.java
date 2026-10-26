package com.example.server.contest;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ContestOperationHttpTests extends ContestHttpFixture {
    @Test
    void replayKeepsItsOriginalReceiptAfterALaterChangeWasAccepted() throws Exception {
        String key = "00000000-0000-0000-0000-000000000009";
        settle(data(client.perform(post("/api/admin/contests/9/publish").header("Idempotency-Key", key))
                .andExpect(status().isAccepted())));
        client.perform(post("/api/admin/contests/9/cancel")).andExpect(status().isAccepted());
        client.perform(post("/api/admin/contests/9/publish").header("Idempotency-Key", key))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.operation.operationId").value(key))
                .andExpect(jsonPath("$.data.operation.state").value("APPLIED"));
    }

    @Test
    void aProblemOwnerOutageAcceptsPublicationWithoutClaimingItIsPublished() throws Exception {
        client.perform(post("/api/admin/contests/9/publish"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.operation.state").value("PREPARING"))
                .andExpect(jsonPath("$.data.operation.effective").value(false));
        client.perform(get("/api/admin/contests/9"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.operation.state").value("PREPARING"));
    }

    @Test
    void aPersistedPublicationResumesAfterTheOwnerRecoversAndASeparateRepublishStillConflicts() throws Exception {
        String accepted = client.perform(post("/api/admin/contests/9/publish")).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String id = json.readTree(accepted).path("data").path("operation").path("operationId").asText();
        owner.available = true;
        client.perform(post("/api/admin/contests/9/operations/" + id + "/resume"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("APPLIED"))
                .andExpect(jsonPath("$.data.effective").value(true));
        client.perform(get("/api/admin/contests/9"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PUBLISHED"));
        client.perform(post("/api/admin/contests/9/publish"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.message").value("CONTEST_NOT_DRAFT"));
    }

    @Test
    void aDraftReferenceChangeSavesItsIntentBeforeCheckingTheProblemOwner() throws Exception {
        catalog.readinessAvailable = false;
        String response = client.perform(put("/api/admin/contests/9").contentType("application/json").content("""
                {"title":"Revised","description":"Statement","scoringMode":"ICPC",
                 "startAt":"2026-10-27T12:00:00","endAt":"2026-10-27T14:00:00",
                 "registrationStartAt":"2026-10-26T10:00:00","registrationEndAt":"2026-10-27T13:00:00",
                 "problems":[{"problemKey":"other","score":1}]}
                """))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.title").value("Practice"))
                .andExpect(jsonPath("$.data.operation.state").value("RESOLVING"))
                .andReturn().getResponse().getContentAsString();
        String id = json.readTree(response).path("data").path("operation").path("operationId").asText();
        owner.available = true;
        catalog.readinessAvailable = true;
        client.perform(post("/api/admin/contests/9/operations/" + id + "/resume"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("APPLIED"));
        client.perform(get("/api/admin/contests/9"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.title").value("Revised"))
                .andExpect(jsonPath("$.data.status").value("DRAFT"))
                .andExpect(jsonPath("$.data.problems[0].problemId").value(8));
    }

    @Test
    void replayingTheSamePublicationKeyReturnsItsReceiptBeforeAndAfterCompletion() throws Exception {
        String key = "00000000-0000-0000-0000-000000000009";
        for (int attempt = 0; attempt < 2; attempt++) {
            client.perform(post("/api/admin/contests/9/publish").header("Idempotency-Key",key))
                    .andExpect(status().isAccepted()).andExpect(jsonPath("$.data.operation.operationId").value(key));
        }
        owner.available = true;
        client.perform(post("/api/admin/contests/9/operations/"+key+"/resume"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("APPLIED"));
        client.perform(post("/api/admin/contests/9/publish").header("Idempotency-Key",key))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.data.operation.operationId").value(key));
    }

    @Test
    void losingTheFinalReceiptKeepsTheEffectiveChangeVisibleUntilTheSameCommandIsConfirmed() throws Exception {
        String response = client.perform(post("/api/admin/contests/9/publish")).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String id = json.readTree(response).path("data").path("operation").path("operationId").asText();
        owner.available = true;
        owner.loseCommitReply = true;
        client.perform(post("/api/admin/contests/9/operations/"+id+"/resume"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("CONFIRMING"))
                .andExpect(jsonPath("$.data.effective").value(true));
        client.perform(get("/api/admin/contests/9"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("PUBLISHED"));
        client.perform(post("/api/admin/contests/9/operations/"+id+"/resume"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("APPLIED"));
    }

    @Test
    void recoveryAfterTheStartBoundaryCompensatesRatherThanPublishingLate() throws Exception {
        String response = client.perform(post("/api/admin/contests/9/publish")).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String id = json.readTree(response).path("data").path("operation").path("operationId").asText();
        clock.instant = Instant.parse("2026-10-27T04:00:00Z");
        owner.available = true;
        client.perform(post("/api/admin/contests/9/operations/"+id+"/resume"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("FAILED"))
                .andExpect(jsonPath("$.data.error").value("CONTEST_START_TIME_ELAPSED"))
                .andExpect(jsonPath("$.data.effective").value(false));
        client.perform(get("/api/admin/contests/9"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.status").value("DRAFT"));
    }

    @Test
    void anUncertainPublicationHidesTheProblemUntilCompensationIsConfirmed() throws Exception {
        String response = client.perform(post("/api/admin/contests/9/publish")).andExpect(status().isAccepted())
                .andReturn().getResponse().getContentAsString();
        String id = json.readTree(response).path("data").path("operation").path("operationId").asText();
        client.perform(post("/internal/v1/contests/problems/visibility").contentType("application/json").content("{\"problemIds\":[7]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.hiddenProblemIds[0]").value(7));
        clock.instant = Instant.parse("2026-10-27T04:00:00Z");
        owner.available = true;
        client.perform(post("/api/admin/contests/9/operations/"+id+"/resume"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.state").value("FAILED"));
        client.perform(post("/internal/v1/contests/problems/visibility").contentType("application/json").content("{\"problemIds\":[7]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.hiddenProblemIds").isEmpty());
    }

}
