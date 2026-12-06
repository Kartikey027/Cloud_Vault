package com.cloudvault;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

/** Phase 1: every response carries a request id and every error is a problem document. */
class ErrorModelIT extends AbstractIntegrationTest {

  @Test
  void everyResponseCarriesARequestId() throws Exception {
    mvc.perform(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(header().exists("X-Request-Id"));
  }

  @Test
  void wellFormedClientRequestIdIsEchoed() throws Exception {
    mvc.perform(get("/actuator/health").header("X-Request-Id", "trace-abc.123"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Request-Id", "trace-abc.123"));
  }

  @Test
  void malformedClientRequestIdIsReplaced() throws Exception {
    mvc.perform(get("/actuator/health").header("X-Request-Id", "not a safe id!"))
        .andExpect(status().isOk())
        .andExpect(header().string("X-Request-Id",
            org.hamcrest.Matchers.not("not a safe id!")));
  }

  @Test
  void unsupportedMethodReturnsProblemDocument() throws Exception {
    mvc.perform(post("/actuator/health"))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("method_not_allowed"))
        .andExpect(jsonPath("$.status").value(405))
        .andExpect(jsonPath("$.type").value("urn:cloudvault:error:method_not_allowed"))
        .andExpect(jsonPath("$.requestId").isNotEmpty())
        .andExpect(jsonPath("$.timestamp").isNotEmpty());
  }

  @Test
  void privatePathsRejectUnauthenticatedCallers() throws Exception {
    mvc.perform(get("/api/v1/me"))
        .andExpect(status().isUnauthorized())
        .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
        .andExpect(jsonPath("$.code").value("unauthorized"))
        .andExpect(jsonPath("$.requestId").isNotEmpty());

    mvc.perform(get("/api/v1/does-not-exist"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void requestIdInProblemDocumentMatchesResponseHeader() throws Exception {
    var result = mvc.perform(post("/actuator/health")).andReturn();

    String header = result.getResponse().getHeader("X-Request-Id");
    assertThat(header).isNotBlank();
    assertThat(result.getResponse().getContentAsString()).contains("\"requestId\":\"" + header + "\"");
  }
}
