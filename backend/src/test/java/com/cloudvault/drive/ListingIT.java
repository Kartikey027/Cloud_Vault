package com.cloudvault.drive;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cloudvault.support.AbstractIntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

/** Phase 3: keyset pagination, ordering and search. */
class ListingIT extends AbstractIntegrationTest {

  private static final Instant BASE = Instant.parse("2026-01-01T00:00:00Z");

  private static final List<String> BY_NAME = List.of(
      "FOLDER:folder-1", "FOLDER:folder-2", "FOLDER:folder-3", "FOLDER:folder-4", "FOLDER:folder-5",
      "FILE:file-1", "FILE:file-2", "FILE:file-3", "FILE:file-4", "FILE:file-5");

  private static final List<String> BY_CREATED_AT = List.of(
      "FOLDER:folder-3", "FOLDER:folder-1", "FOLDER:folder-5", "FOLDER:folder-2", "FOLDER:folder-4",
      "FILE:file-2", "FILE:file-4", "FILE:file-1", "FILE:file-5", "FILE:file-3");

  private TestUser ada;
  private TestUser bob;

  @BeforeEach
  void signIn() throws Exception {
    ada = registerAndLogin("ada@example.com");
    bob = registerAndLogin("bob@example.com");
  }

  /** Five folders and five files whose creation order differs from their name order. */
  private void seedDrive() {
    insertFolderAt(ada.id(), null, "folder-1", BASE.plusSeconds(60));
    insertFolderAt(ada.id(), null, "folder-2", BASE.plusSeconds(240));
    insertFolderAt(ada.id(), null, "folder-3", BASE);
    insertFolderAt(ada.id(), null, "folder-4", BASE.plusSeconds(300));
    insertFolderAt(ada.id(), null, "folder-5", BASE.plusSeconds(120));
    insertFileAt(ada.id(), null, "file-1", BASE.plusSeconds(120));
    insertFileAt(ada.id(), null, "file-2", BASE);
    insertFileAt(ada.id(), null, "file-3", BASE.plusSeconds(300));
    insertFileAt(ada.id(), null, "file-4", BASE.plusSeconds(60));
    insertFileAt(ada.id(), null, "file-5", BASE.plusSeconds(240));
  }

  /** Follows every {@code nextCursor} and returns the concatenated labels. */
  private List<String> collect(TestUser user, String uriWithQuery) throws Exception {
    List<String> labels = new ArrayList<>();
    String cursor = null;
    int pages = 0;
    do {
      String uri = uriWithQuery + (cursor == null ? "" : "&cursor=" + cursor);
      String response = getJson(user, uri);
      labels.addAll(itemLabels(response));
      cursor = JsonPath.read(response, "$.nextCursor");
      assertThat(++pages).isLessThan(25);
    } while (cursor != null);
    return labels;
  }

  /** Descending order keeps folders before files; only the order inside each group flips. */
  private static List<String> reversed(List<String> values) {
    List<String> result = new ArrayList<>(values);
    Collections.reverse(result);
    int files = (int) result.stream().filter(label -> label.startsWith("FILE:")).count();
    // Reversing put the files first; rotating left by their count swaps the two groups back.
    Collections.rotate(result, -files);
    return List.copyOf(result);
  }

  @Test
  void listsFoldersBeforeFilesOrderedByName() throws Exception {
    seedDrive();

    String response = getJson(ada, "/api/v1/folders/root/children");

    assertThat(itemLabels(response)).containsExactlyElementsOf(BY_NAME);
    assertThat((Object) JsonPath.read(response, "$.nextCursor")).isNull();
  }

  @Test
  void paginatesAcrossTheFolderFileBoundaryWithoutDuplicates() throws Exception {
    seedDrive();

    assertThat(collect(ada, "/api/v1/folders/root/children?limit=3"))
        .containsExactlyElementsOf(BY_NAME);
    assertThat(collect(ada, "/api/v1/folders/root/children?limit=4"))
        .containsExactlyElementsOf(BY_NAME);
    // Exactly as many folders as the page size: the next page must start with the first file.
    assertThat(collect(ada, "/api/v1/folders/root/children?limit=5"))
        .containsExactlyElementsOf(BY_NAME);
    assertThat(collect(ada, "/api/v1/folders/root/children?limit=1"))
        .containsExactlyElementsOf(BY_NAME);
    assertThat(collect(ada, "/api/v1/folders/root/children?limit=10"))
        .containsExactlyElementsOf(BY_NAME);
  }

  @Test
  void pageSizeControlsTheNumberOfPages() throws Exception {
    seedDrive();

    assertThat(countPages("/api/v1/folders/root/children?limit=3")).isEqualTo(4);
    assertThat(countPages("/api/v1/folders/root/children?limit=5")).isEqualTo(2);
    assertThat(countPages("/api/v1/folders/root/children?limit=9")).isEqualTo(2);
    assertThat(countPages("/api/v1/folders/root/children?limit=10")).isEqualTo(1);
  }

  @Test
  void sortsByNameOrCreationTimeInBothDirections() throws Exception {
    seedDrive();

    assertThat(collect(ada, "/api/v1/folders/root/children?sort=name&order=asc"))
        .containsExactlyElementsOf(BY_NAME);
    assertThat(collect(ada, "/api/v1/folders/root/children?sort=name&order=desc"))
        .containsExactlyElementsOf(reversed(BY_NAME));
    assertThat(collect(ada, "/api/v1/folders/root/children?sort=createdAt&order=asc"))
        .containsExactlyElementsOf(BY_CREATED_AT);
    assertThat(collect(ada, "/api/v1/folders/root/children?sort=createdAt&order=desc"))
        .containsExactlyElementsOf(reversed(BY_CREATED_AT));

    // Every sort is paginated the same way.
    assertThat(collect(ada, "/api/v1/folders/root/children?sort=createdAt&order=desc&limit=3"))
        .containsExactlyElementsOf(reversed(BY_CREATED_AT));
  }

  @Test
  void validatesPaginationParameters() throws Exception {
    seedDrive();

    mvc.perform(get("/api/v1/folders/root/children?limit=0")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"));
    mvc.perform(get("/api/v1/folders/root/children?limit=abc")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_parameter"));
    mvc.perform(get("/api/v1/folders/root/children?sort=size")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_parameter"));
    mvc.perform(get("/api/v1/folders/root/children?order=sideways")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_parameter"));

    // A limit above the maximum is capped, not rejected.
    mvc.perform(get("/api/v1/folders/root/children?limit=1000")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.items.length()").value(10));
  }

  @Test
  void cursorIsBoundToItsListing() throws Exception {
    seedDrive();
    String cursor = JsonPath.read(getJson(ada, "/api/v1/folders/root/children?limit=2"), "$.nextCursor");
    assertThat((Object) cursor).isNotNull();
    UUID holder = createFolder(ada, "Holder", null);

    List<String> rejected = List.of(
        "/api/v1/folders/" + holder + "/children?limit=2&cursor=" + cursor,
        "/api/v1/folders/root/children?limit=2&cursor=" + cursor + "&order=desc",
        "/api/v1/folders/root/children?limit=2&cursor=" + cursor + "&sort=createdAt",
        "/api/v1/folders/root/children?limit=2&cursor=not-a-cursor",
        "/api/v1/search?q=folder&cursor=" + cursor,
        "/api/v1/activity?cursor=" + cursor);
    for (String uri : rejected) {
      mvc.perform(get(uri).header(HttpHeaders.AUTHORIZATION, ada.bearer()))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.code").value("invalid_cursor"));
    }

    // The same cursor still works on its own listing.
    mvc.perform(get("/api/v1/folders/root/children?limit=2&cursor=" + cursor)
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isOk());
  }

  @Test
  void hidesDeletedItemsAndKeepsPaging() throws Exception {
    seedDrive();
    String firstPage = getJson(ada, "/api/v1/folders/root/children?limit=4");
    String cursor = JsonPath.read(firstPage, "$.nextCursor");

    // Delete an item that the next page would have contained.
    UUID doomed = UUID.fromString(
        JsonPath.read(getJson(ada, "/api/v1/folders/root/children?limit=5"), "$.items[4].folder.id"));
    mvc.perform(delete("/api/v1/folders/" + doomed).header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isNoContent());

    String secondPage = getJson(ada, "/api/v1/folders/root/children?limit=4&cursor=" + cursor);
    assertThat(itemLabels(secondPage))
        .containsExactly("FILE:file-1", "FILE:file-2", "FILE:file-3", "FILE:file-4");
  }

  @Test
  void ordersNamesWithSeparatorsAndNonAsciiCharactersStably() throws Exception {
    insertFolderAt(ada.id(), null, "a|b", BASE);
    insertFolderAt(ada.id(), null, "50% off", BASE);
    insertFolderAt(ada.id(), null, "Ünïcodé", BASE);
    insertFileAt(ada.id(), null, "sp ace.txt", BASE);

    // Byte order of the lower-cased name: digits < ASCII letters < multi-byte characters.
    List<String> expected = List.of(
        "FOLDER:50% off", "FOLDER:a|b", "FOLDER:Ünïcodé", "FILE:sp ace.txt");

    assertThat(itemLabels(getJson(ada, "/api/v1/folders/root/children")))
        .containsExactlyElementsOf(expected);
    assertThat(collect(ada, "/api/v1/folders/root/children?limit=1"))
        .containsExactlyElementsOf(expected);
  }

  @Test
  void searchMatchesSubstringCaseInsensitively() throws Exception {
    insertFolder(ada.id(), null, "Quarterly Reports");
    insertFolder(ada.id(), null, "Invoices");
    insertFile(ada.id(), null, "report-q1.pdf");
    insertFile(ada.id(), null, "budget.xlsx");
    insertFile(ada.id(), null, "100% done.txt");
    insertFile(bob.id(), null, "report-bob.pdf");

    assertThat(itemLabels(getJson(ada, "/api/v1/search?q=REPORT")))
        .containsExactly("FOLDER:Quarterly Reports", "FILE:report-q1.pdf");
    assertThat(itemLabels(getJson(ada, "/api/v1/search?q=report&type=FILE")))
        .containsExactly("FILE:report-q1.pdf");
    assertThat(itemLabels(getJson(ada, "/api/v1/search?q=report&type=FOLDER")))
        .containsExactly("FOLDER:Quarterly Reports");
    assertThat(itemLabels(getJson(ada, "/api/v1/search?q=bud")))
        .containsExactly("FILE:budget.xlsx");

    // Wildcard characters typed by the user are literal, not SQL wildcards.
    assertThat(itemLabels(getJson(ada, "/api/v1/search?q=%")))
        .containsExactly("FILE:100% done.txt");
    assertThat(itemLabels(getJson(ada, "/api/v1/search?q=_"))).isEmpty();
  }

  @Test
  void searchPaginatesAndBindsTheCursorToTheQuery() throws Exception {
    for (int index = 1; index <= 3; index++) {
      insertFolder(ada.id(), null, "match-" + index);
      insertFile(ada.id(), null, "match-" + (char) ('a' + index - 1));
    }
    insertFolder(ada.id(), null, "unrelated");

    List<String> expected = List.of(
        "FOLDER:match-1", "FOLDER:match-2", "FOLDER:match-3",
        "FILE:match-a", "FILE:match-b", "FILE:match-c");

    assertThat(itemLabels(getJson(ada, "/api/v1/search?q=match"))).containsExactlyElementsOf(expected);
    assertThat(collect(ada, "/api/v1/search?q=match&limit=2")).containsExactlyElementsOf(expected);
    assertThat(collect(ada, "/api/v1/search?q=match&type=FILE&limit=1"))
        .containsExactly("FILE:match-a", "FILE:match-b", "FILE:match-c");

    String cursor = JsonPath.read(getJson(ada, "/api/v1/search?q=match&limit=2"), "$.nextCursor");
    mvc.perform(get("/api/v1/search?q=other&limit=2&cursor=" + cursor)
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_cursor"));
    mvc.perform(get("/api/v1/search?q=match&type=FILE&limit=2&cursor=" + cursor)
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_cursor"));
  }

  @Test
  void searchRequiresAQueryAndExcludesDeletedItems() throws Exception {
    UUID folder = insertFolder(ada.id(), null, "Temporary Report");
    insertFile(ada.id(), folder, "inside.txt");

    mvc.perform(get("/api/v1/search").header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("missing_parameter"));
    // A URI is passed as-is so the encoded blanks reach the server the way a client sends them.
    mvc.perform(get(URI.create("/api/v1/search?q=%20%20"))
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"));
    mvc.perform(get("/api/v1/search?q=" + "x".repeat(201))
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("validation_error"));
    mvc.perform(get("/api/v1/search?q=report&type=DOCUMENT")
            .header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.code").value("invalid_parameter"));

    assertThat(itemLabels(getJson(ada, "/api/v1/search?q=temp")))
        .containsExactly("FOLDER:Temporary Report");
    mvc.perform(delete("/api/v1/folders/" + folder).header(HttpHeaders.AUTHORIZATION, ada.bearer()))
        .andExpect(status().isNoContent());
    assertThat(itemLabels(getJson(ada, "/api/v1/search?q=temp"))).isEmpty();
    assertThat(itemLabels(getJson(ada, "/api/v1/search?q=inside"))).isEmpty();
  }

  private int countPages(String uriWithQuery) throws Exception {
    int pages = 0;
    String cursor = null;
    do {
      String response = getJson(ada, uriWithQuery + (cursor == null ? "" : "&cursor=" + cursor));
      cursor = JsonPath.read(response, "$.nextCursor");
      pages++;
    } while (cursor != null);
    return pages;
  }
}
