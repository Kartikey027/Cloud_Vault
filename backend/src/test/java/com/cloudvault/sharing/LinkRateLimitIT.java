package com.cloudvault.sharing;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractStorageRedisIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MvcResult;

/**
 * The public link endpoints are called without a token, so they have their own rate-limit budget
 * counted by remote address. A signed-in caller is counted against the ordinary API budget.
 */
@TestPropertySource(properties = {
    "cloudvault.rate-limit.enabled=true",
    "cloudvault.rate-limit.share-link.limit=2",
    // An hour, so the window cannot end between two requests of this test.
    "cloudvault.rate-limit.share-link.window=1h",
    "cloudvault.rate-limit.api.limit=100",
    "cloudvault.rate-limit.auth.limit=100"
})
class LinkRateLimitIT extends AbstractStorageRedisIntegrationTest {

  @Test
  void anonymousLinkCallsAreLimitedSeparatelyFromSignedInOnes() throws Exception {
    TestUser owner = registerAndLogin("rate-link-owner@example.com");
    UUID file = uploadFile(owner, "shared.bin", null, randomContent(512, 21));
    MvcResult created = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
            .post("/api/v1/shares")
            .header(HttpHeaders.AUTHORIZATION, owner.bearer())
            .contentType(JSON)
            .content(jsonBody(body(
                "resourceType", "FILE", "resourceId", file, "permission", "DOWNLOAD"))))
        .andExpect(status().isCreated())
        .andReturn();
    String token = JsonPath.read(created.getResponse().getContentAsString(), "$.token");

    mvc.perform(get("/api/v1/shares/" + token)).andExpect(status().isOk());
    // The owner opening the link while signed in is an ordinary API call, not a link call.
    mvc.perform(get("/api/v1/shares/" + token).header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isOk());
    mvc.perform(get("/api/v1/shares/" + token)).andExpect(status().isOk());
    mvc.perform(get("/api/v1/shares/" + token))
        .andExpect(status().isTooManyRequests())
        .andExpect(jsonPath("$.code").value("rate_limited"));

    // The owner's API budget is untouched.
    mvc.perform(get("/api/v1/me").header(HttpHeaders.AUTHORIZATION, owner.bearer()))
        .andExpect(status().isOk());
  }
}
