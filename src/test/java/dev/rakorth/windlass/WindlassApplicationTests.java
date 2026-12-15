package dev.rakorth.windlass;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.ObjectMapper;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class WindlassApplicationTests {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @BeforeEach
    void clear() { jdbc.update("DELETE FROM notifications"); }

    @Test
    void dashboardAggregatesAllSourcesAndFillsSevenUtcDays() throws Exception {
        var today = java.time.LocalDate.now(java.time.ZoneOffset.UTC);
        for (int i = 0; i < 125; i++) {
            jdbc.update("INSERT INTO notifications (id, title, description, notification_source, received_on, metadata_map, external_links, unread) VALUES (?, 'Update', '', ?, ?, '{}', '{}', ?)",
                    "dashboard-" + i, i < 120 ? "CI" : "Email", today + "T12:00:00Z", i < 110 ? 1 : 0);
        }
        jdbc.update("INSERT INTO notifications (id, title, description, notification_source, received_on, metadata_map, external_links, unread) VALUES ('old', 'Old', '', 'Archive', ?, '{}', '{}', 1)",
                today.minusDays(10) + "T00:00:00Z");
        mvc.perform(get("/api/notifications/dashboard"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(126))
                .andExpect(jsonPath("$.unread").value(111))
                .andExpect(jsonPath("$.sources[0].source").value("CI"))
                .andExpect(jsonPath("$.sources[0].unread").value(110))
                .andExpect(jsonPath("$.sources[2].source").value("Email"))
                .andExpect(jsonPath("$.sources[2].unread").value(0))
                .andExpect(jsonPath("$.activity.length()").value(7))
                .andExpect(jsonPath("$.activity[0].total").value(0))
                .andExpect(jsonPath("$.activity[6].total").value(125))
                .andExpect(jsonPath("$.recentUnread.length()").value(5))
                .andExpect(jsonPath("$.recentUnread[0].unread").value(true));
        mvc.perform(get("/api/notifications?unread=true"))
                .andExpect(jsonPath("$.totalElements").value(111));
    }

    @Test
    void emptyDashboardHasZeroCountsAndSevenDays() throws Exception {
        mvc.perform(get("/api/notifications/dashboard"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.total").value(0))
                .andExpect(jsonPath("$.unread").value(0))
                .andExpect(jsonPath("$.sources").isEmpty())
                .andExpect(jsonPath("$.recentUnread").isEmpty())
                .andExpect(jsonPath("$.activity.length()").value(7))
                .andExpect(jsonPath("$.activity[6].total").value(0));
        mvc.perform(get("/dashboard.html")).andExpect(status().isOk());
    }

    @Test
    void completeCrudLifecycle() throws Exception {
        var result = mvc.perform(post("/api/notifications").contentType("application/json").content("""
                {"title":"Build complete","description":"Ready to deploy","notification_source":"CI",
                 "received_on":"2026-01-01T12:00:00Z","metadata_map":{"attempt":2,"tags":["release"],"nested":{"ok":true}}}
                """))
                .andExpect(status().isCreated()).andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.metadata_map.nested.ok").value(true)).andReturn();
        String id = json.readTree(result.getResponse().getContentAsString()).get("id").asString();
        String path = "/api/notifications/" + id;
        mvc.perform(get(path)).andExpect(status().isOk()).andExpect(jsonPath("$.title").value("Build complete"));
        mvc.perform(get("/api/notifications")).andExpect(jsonPath("$.items.length()").value(1));
        mvc.perform(put(path).contentType("application/json").content("""
                {"title":"Updated","notification_source":"Email","metadata_map":{"priority":"high"}}
                """))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.received_on").value("2026-01-01T12:00:00Z"));
        mvc.perform(get(path)).andExpect(jsonPath("$.title").value("Updated"))
                .andExpect(jsonPath("$.metadata_map.priority").value("high"));
        mvc.perform(delete(path)).andExpect(status().isNoContent());
        mvc.perform(get(path)).andExpect(status().isNotFound());
        mvc.perform(delete(path)).andExpect(status().isNotFound());
        mvc.perform(put(path).contentType("application/json").content("""
                {"title":"Missing","notification_source":"CI"}
                """ )).andExpect(status().isNotFound());
        mvc.perform(get("/api/notifications")).andExpect(jsonPath("$.items.length()").value(0));
    }

    @Test
    void defaultsAndValidation() throws Exception {
        mvc.perform(post("/api/notifications").contentType("application/json").content("""
                {"title":"  Hello  ","notification_source":" App "}
                """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.title").value("Hello"))
                .andExpect(jsonPath("$.description").value(""))
                .andExpect(jsonPath("$.received_on").isNotEmpty()).andExpect(jsonPath("$.metadata_map").isMap());
        for (String invalid : new String[]{
                "{}", "{\"title\":\"  \",\"notification_source\":\"app\"}",
                "{\"title\":\"Hello\",\"notification_source\":\"app\",\"received_on\":\"bad-date\"}",
                "{\"title\":\"Hello\",\"notification_source\":\"app\",\"metadata_map\":[]}"}) {
            mvc.perform(post("/api/notifications").contentType("application/json").content(invalid))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void externalLinksRoundTripAndValidation() throws Exception {
        String body = """
                {"title":"Issue","notification_source":"GitHub","external_links":{"Issue":"https://github.com/example/issues/1"}}
                """;
        var result = mvc.perform(post("/api/notifications").contentType("application/json").content(body))
                .andExpect(status().isCreated()).andReturn();
        String id = json.readTree(result.getResponse().getContentAsString()).get("id").asString();
        String path = "/api/notifications/" + id;
        mvc.perform(get(path)).andExpect(jsonPath("$.external_links.Issue").value("https://github.com/example/issues/1"));
        mvc.perform(get("/api/notifications")).andExpect(jsonPath("$.items[0].external_links.Issue").exists());
        mvc.perform(put(path).contentType("application/json").content(body.replace("https://github.com/example/issues/1", "http://localhost:9000/ticket")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.external_links.Issue").value("http://localhost:9000/ticket"));
        for (String url : new String[]{"javascript:alert(1)", "data:text/html,hello", "/relative", "https://", "not a url"}) {
            mvc.perform(put(path).contentType("application/json").content(body.replace("https://github.com/example/issues/1", url)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(get(path)).andExpect(jsonPath("$.external_links.Issue").value("http://localhost:9000/ticket"));
        mvc.perform(put(path).contentType("application/json").content("""
                {"title":"Issue","notification_source":"GitHub"}
                """ )).andExpect(status().isOk()).andExpect(jsonPath("$.external_links").isEmpty());
    }

    @Test
    void createWithExternalIdReturnsExistingNotificationInsteadOfDuplicating() throws Exception {
        var first = mvc.perform(post("/api/notifications").contentType("application/json").content("""
                {"title":"Build 42 failed","notification_source":"CI","external_id":" build-42 "}
                """))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.external_id").value("build-42")).andReturn();
        String id = json.readTree(first.getResponse().getContentAsString()).get("id").asString();
        mvc.perform(patch("/api/notifications/" + id + "/seen")).andExpect(status().isOk());

        mvc.perform(post("/api/notifications").contentType("application/json").content("""
                {"title":"Retried with different text","notification_source":"CI","external_id":"build-42"}
                """))
                .andExpect(status().isOk()).andExpect(header().string("Location", "/api/notifications/" + id))
                .andExpect(jsonPath("$.id").value(id)).andExpect(jsonPath("$.title").value("Build 42 failed"))
                .andExpect(jsonPath("$.unread").value(false));
        mvc.perform(post("/api/notifications").contentType("application/json").content("""
                {"title":"Same key, other source","notification_source":"Email","external_id":"build-42"}
                """)).andExpect(status().isCreated());
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/api/notifications").contentType("application/json").content("""
                    {"title":"No key","notification_source":"CI"}
                    """)).andExpect(status().isCreated()).andExpect(jsonPath("$.external_id").doesNotExist());
        }
        mvc.perform(get("/api/notifications")).andExpect(jsonPath("$.totalElements").value(4));

        mvc.perform(delete("/api/notifications/" + id)).andExpect(status().isNoContent());
        mvc.perform(post("/api/notifications").contentType("application/json").content("""
                {"title":"Build 42 failed again","notification_source":"CI","external_id":"build-42"}
                """)).andExpect(status().isCreated()).andExpect(jsonPath("$.id").value(org.hamcrest.Matchers.not(id)));

        for (String invalid : new String[]{"\"\"", "\"   \"", "\"" + "x".repeat(201) + "\""}) {
            mvc.perform(post("/api/notifications").contentType("application/json")
                            .content("{\"title\":\"Bad\",\"notification_source\":\"CI\",\"external_id\":" + invalid + "}"))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void updatePreservesExternalIdAndRejectsSourceCollisions() throws Exception {
        var result = mvc.perform(post("/api/notifications").contentType("application/json").content("""
                {"title":"Ticket","notification_source":"Jira","external_id":"PROJ-1"}
                """)).andExpect(status().isCreated()).andReturn();
        String path = "/api/notifications/" + json.readTree(result.getResponse().getContentAsString()).get("id").asString();
        mvc.perform(put(path).contentType("application/json").content("""
                {"title":"Ticket updated","notification_source":"Jira","external_id":"ignored"}
                """)).andExpect(status().isOk()).andExpect(jsonPath("$.external_id").value("PROJ-1"));
        mvc.perform(post("/api/notifications").contentType("application/json").content("""
                {"title":"Other","notification_source":"GitHub","external_id":"PROJ-1"}
                """)).andExpect(status().isCreated());
        mvc.perform(put(path).contentType("application/json").content("""
                {"title":"Moved","notification_source":"GitHub"}
                """)).andExpect(status().isConflict());
        mvc.perform(get(path)).andExpect(jsonPath("$.notification_source").value("Jira"));
    }

    @Test
    void unreadStatePersistsAndSurvivesEdits() throws Exception {
        String body = """
                {"title":"New notification","notification_source":"App"}
                """;
        var result = mvc.perform(post("/api/notifications").contentType("application/json").content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.unread").value(true)).andReturn();
        String id = json.readTree(result.getResponse().getContentAsString()).get("id").asString();
        String path = "/api/notifications/" + id;
        mvc.perform(get(path)).andExpect(jsonPath("$.unread").value(true));
        mvc.perform(put(path).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unread").value(true));
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(patch(path + "/seen")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.unread").value(false))
                    .andExpect(jsonPath("$.title").value("New notification"));
        }
        mvc.perform(get(path)).andExpect(jsonPath("$.unread").value(false));
        mvc.perform(get("/api/notifications")).andExpect(jsonPath("$.items[0].unread").value(false));
        mvc.perform(put(path).contentType("application/json").content(body.replace("New notification", "Edited")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unread").value(false));
        mvc.perform(get(path)).andExpect(jsonPath("$.unread").value(false))
                .andExpect(jsonPath("$.title").value("Edited"));
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(patch(path + "/unread")).andExpect(status().isOk())
                    .andExpect(jsonPath("$.unread").value(true))
                    .andExpect(jsonPath("$.title").value("Edited"));
        }
        mvc.perform(get(path)).andExpect(jsonPath("$.unread").value(true));
        mvc.perform(get("/api/notifications?unread=true")).andExpect(jsonPath("$.items[0].id").value(id));
        mvc.perform(put(path).contentType("application/json").content(body))
                .andExpect(status().isOk()).andExpect(jsonPath("$.unread").value(true));
        mvc.perform(patch(path + "/seen")).andExpect(jsonPath("$.unread").value(false));
        mvc.perform(patch("/api/notifications/missing/unread")).andExpect(status().isNotFound());
        mvc.perform(patch("/api/notifications/missing/seen")).andExpect(status().isNotFound());
    }

    @Test
    void paginationAndUnreadFiltering() throws Exception {
        for (int i = 0; i < 5; i++) {
            jdbc.update("INSERT INTO notifications (id, title, description, notification_source, received_on, metadata_map, external_links, unread) VALUES (?, ?, '', 'CI', ?, '{}', '{}', ?)",
                    "id-" + i, "Item " + i, "2026-01-01T00:00:00Z", i % 2);
        }
        mvc.perform(get("/api/notifications"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20)).andExpect(jsonPath("$.totalElements").value(5));
        mvc.perform(get("/api/notifications?page=1&size=2"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[0].id").value("id-2"))
                .andExpect(jsonPath("$.items[1].id").value("id-3"))
                .andExpect(jsonPath("$.totalPages").value(3));
        mvc.perform(get("/api/notifications?page=2&size=2"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value("id-4"));
        mvc.perform(get("/api/notifications?unread=true&size=1&page=1"))
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value("id-3"))
                .andExpect(jsonPath("$.items[0].unread").value(true))
                .andExpect(jsonPath("$.totalElements").value(2))
                .andExpect(jsonPath("$.totalPages").value(2));
        mvc.perform(get("/api/notifications?unread=false"))
                .andExpect(jsonPath("$.items.length()").value(3))
                .andExpect(jsonPath("$.items[0].unread").value(false))
                .andExpect(jsonPath("$.totalElements").value(3));
        mvc.perform(get("/api/notifications?page=2147483647&size=100"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        for (String query : new String[]{"page=-1", "size=0", "size=101", "page=abc", "unread=invalid"}) {
            mvc.perform(get("/api/notifications?" + query)).andExpect(status().isBadRequest());
        }
        jdbc.update("DELETE FROM notifications");
        mvc.perform(get("/api/notifications?unread=true"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.totalElements").value(0))
                .andExpect(jsonPath("$.totalPages").value(0));
    }

    @Test
    void sourceFilteringUsesExactMatchesBeforePaginationAndCombinesWithUnread() throws Exception {
        mvc.perform(get("/api/notifications/sources"))
                .andExpect(status().isOk()).andExpect(jsonPath("$").isEmpty());
        String[] sources = {"CI", "Email", "CI", "ci", "CI%_'"};
        for (int i = 0; i < sources.length; i++) {
            jdbc.update("INSERT INTO notifications (id, title, description, notification_source, received_on, metadata_map, external_links, unread) VALUES (?, 'Item', '', ?, '2026-01-01T00:00:00Z', '{}', '{}', ?)",
                    "source-" + i, sources[i], i == 0 ? 0 : 1);
        }
        mvc.perform(get("/api/notifications/sources"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath("$[0]").value("CI"))
                .andExpect(jsonPath("$[1]").value("CI%_'"))
                .andExpect(jsonPath("$[2]").value("Email"))
                .andExpect(jsonPath("$[3]").value("ci"));
        mvc.perform(get("/api/notifications").param("source", "CI").param("size", "1").param("page", "1"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].id").value("source-2"))
                .andExpect(jsonPath("$.totalElements").value(2)).andExpect(jsonPath("$.totalPages").value(2));
        for (boolean unread : new boolean[]{true, false}) {
            mvc.perform(get("/api/notifications").param("source", "CI").param("unread", Boolean.toString(unread)))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].id").value(unread ? "source-2" : "source-0"))
                    .andExpect(jsonPath("$.totalElements").value(1));
        }
        mvc.perform(get("/api/notifications").param("source", "CI%_'"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].id").value("source-4"))
                .andExpect(jsonPath("$.totalElements").value(1));
        for (String source : new String[]{"missing", ""}) {
            mvc.perform(get("/api/notifications").param("source", source))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty())
                    .andExpect(jsonPath("$.totalElements").value(0)).andExpect(jsonPath("$.totalPages").value(0));
        }
    }

    @Test
    void removedAutomationRoutesAreUnavailable() throws Exception {
        for (String path : new String[]{"/automations", "/backups.html", "/backups.js",
                "/api/automations/backups/status", "/api/automations/backups/recovery"}) {
            mvc.perform(get(path)).andExpect(status().isNotFound());
        }
        for (String path : new String[]{"/api/automations/backups", "/api/automations/backups/restore"}) {
            mvc.perform(post(path)).andExpect(status().isNotFound());
        }
    }

    @Test
    void taskAndTemplateRoutesAreUnavailable() throws Exception {
        for (String path : new String[]{"/tasks.html", "/task.html", "/tasks.js", "/task.js", "/task-editor.js",
                "/api/tasks", "/api/tasks/old-id", "/api/task-templates", "/api/task-templates/old-id"}) {
            mvc.perform(get(path)).andExpect(status().isNotFound());
        }
        for (String path : new String[]{"/api/tasks", "/api/task-templates", "/api/task-templates/old-id/tasks"}) {
            mvc.perform(post(path).contentType("application/json").content("{}"))
                    .andExpect(status().isNotFound());
        }
        mvc.perform(patch("/api/tasks/old-id/steps/0/status").contentType("application/json")
                .content("{\"status\":\"DONE\"}")).andExpect(status().isNotFound());
        for (String path : new String[]{"/index.html", "/dashboard.html", "/notification.html", "/ref-docs.html", "/json-conf.html"}) {
            mvc.perform(get(path)).andExpect(status().isOk())
                    .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("/tasks.html"))));
        }
    }

    @Test
    void newestFirstAndUiAvailable() throws Exception {
        for (String timestamp : new String[]{"2025-01-01T00:00:00Z", "2026-01-01T00:00:00Z"}) {
            mvc.perform(post("/api/notifications").contentType("application/json").content(
                    "{\"title\":\"Update\",\"notification_source\":\"CI\",\"received_on\":\"" + timestamp + "\"}"))
                    .andExpect(status().isCreated());
        }
        mvc.perform(get("/api/notifications"))
                .andExpect(jsonPath("$.items[0].received_on").value("2026-01-01T00:00:00Z"));
        mvc.perform(get("/index.html")).andExpect(status().isOk());
        mvc.perform(get("/app.js")).andExpect(status().isOk());
    }
}
