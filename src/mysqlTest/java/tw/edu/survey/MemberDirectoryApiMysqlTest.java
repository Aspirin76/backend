package tw.edu.survey;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import com.jayway.jsonpath.JsonPath;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import tw.edu.survey.security.JwtIssuer;
import tw.edu.survey.service.QuizUserService.AuthenticatedUser;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Transactional
class MemberDirectoryApiMysqlTest {
    private static final String PATH = "/api/super-admin/members";

    @Autowired
    private WebApplicationContext webContext;

    @Autowired
    private FilterChainProxy securityFilterChain;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private JwtIssuer jwtIssuer;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(webContext).addFilters(securityFilterChain).build();
    }

    @Test
    void onlySuperAdminsMayListMembers() throws Exception {
        mvc.perform(get(PATH)).andExpect(status().isUnauthorized());
        for (String role : List.of("MEMBER", "ADMIN")) {
            request(createUser(role, false), get(PATH)).andExpect(status().isForbidden());
        }
        request(createUser("SUPER_ADMIN", false), get(PATH)).andExpect(status().isOk());
    }

    @Test
    void listsMembersInAccountOrderAndHonorsTenItemPages() throws Exception {
        String reviewer = createUser("SUPER_ADMIN", false);
        for (int i = 0; i < 11; i++) {
            createUser("MEMBER", false);
        }
        List<String> sorted = jdbc.queryForList("SELECT account FROM quiz_user ORDER BY account", String.class);

        String first = body(request(reviewer, get(PATH))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "no-store"))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.pageSize").value(10))
                .andExpect(jsonPath("$.data.totalItems").value(sorted.size()))
                .andExpect(jsonPath("$.data.totalPages").value(Math.ceilDiv(sorted.size(), 10))));
        String second = body(request(reviewer, get(PATH).param("page", "2"))
                .andExpect(jsonPath("$.data.page").value(2)));
        assertThat(JsonPath.<List<String>>read(first, "$.data.items[*].account"))
                .containsExactlyElementsOf(sorted.subList(0, 10));
        assertThat(JsonPath.<List<String>>read(second, "$.data.items[*].account"))
                .containsExactlyElementsOf(sorted.subList(10, Math.min(20, sorted.size())));

        request(reviewer, get(PATH).param("page", String.valueOf(Integer.MAX_VALUE)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items").isEmpty())
                .andExpect(jsonPath("$.data.totalItems").value(sorted.size()));
    }

    @Test
    void combinesRoleAndSuspensionFiltersAndReturnsOnlyDirectoryFields() throws Exception {
        String reviewer = createUser("SUPER_ADMIN", false);
        String suspended = createUser("ADMIN", true);
        String active = createUser("ADMIN", false);
        createUser("MEMBER", true);

        assertFilteredMember(reviewer, suspended, true);
        assertFilteredMember(reviewer, active, false);
        String roleOnly = body(request(reviewer, get(PATH).param("role", "ADMIN")));
        assertThat(JsonPath.<List<String>>read(roleOnly, "$.data.items[*].role")).containsOnly("ADMIN");
        String suspendedOnly = body(request(reviewer, get(PATH).param("suspended", "true")));
        assertThat(JsonPath.<List<Boolean>>read(suspendedOnly, "$.data.items[*].suspended")).containsOnly(true);
    }

    @Test
    void rejectsInvalidFiltersAndPageNumbers() throws Exception {
        String reviewer = createUser("SUPER_ADMIN", false);
        request(reviewer, get(PATH).param("role", "INVALID")).andExpect(status().isBadRequest());
        request(reviewer, get(PATH).param("suspended", "maybe")).andExpect(status().isBadRequest());
        for (String page : List.of("0", "-1", "x", "2147483648")) {
            request(reviewer, get(PATH).param("page", page)).andExpect(status().isBadRequest());
        }
    }

    private void assertFilteredMember(String reviewer, String account, boolean suspended) throws Exception {
        List<String> expected = jdbc.queryForList("""
                SELECT account FROM quiz_user WHERE role = 'ADMIN' AND is_suspended = ? ORDER BY account
                """, String.class, suspended);
        int position = expected.indexOf(account);
        assertThat(position).isNotNegative();
        String response = body(request(reviewer, get(PATH).param("role", "ADMIN")
                .param("suspended", String.valueOf(suspended)).param("page", String.valueOf(position / 10 + 1)))
                .andExpect(jsonPath("$.data.totalItems").value(expected.size())));
        List<Map<String, Object>> items = JsonPath.read(response, "$.data.items");
        assertThat(items).allSatisfy(item -> assertThat(item)
                .containsEntry("role", "ADMIN").containsEntry("suspended", suspended));
        assertThat(items.get(position % 10)).containsEntry("account", account)
                .containsEntry("name", "目錄測試").containsEntry("verified", true)
                .hasEntrySatisfying("createdAt", value -> assertThat(value.toString()).endsWith("Z"))
                .hasEntrySatisfying("updatedAt", value -> assertThat(value.toString()).endsWith("Z"))
                .doesNotContainKeys("password", "passwordHash", "email", "phone", "birthDate", "authVersion");
    }

    private ResultActions request(String account, MockHttpServletRequestBuilder request) throws Exception {
        String token = jwtIssuer.issue(new AuthenticatedUser(account, "MEMBER", 0)).value();
        return mvc.perform(request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private static String body(ResultActions request) throws Exception {
        return request.andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private String createUser(String role, boolean suspended) {
        String account = "directory_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO quiz_user (account, password, name, phone, email, birth_date, role,
                    is_verified, is_suspended, auth_version, created_at, updated_at)
                VALUES (?, 'unused', '目錄測試', '0900000000', ?, '2000-01-01', ?,
                    1, ?, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))
                """, account, account + "@example.invalid", role, suspended);
        return account;
    }
}
