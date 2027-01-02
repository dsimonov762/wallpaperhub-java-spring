package dev.wallpaperhub.account.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.wallpaperhub.platform.i18n.Messages;
import dev.wallpaperhub.platform.problem.ProblemExceptionHandler;
import dev.wallpaperhub.platform.problem.Problems;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

/** The routes of {@code /api/v1/users}: what they take from the request, what they hand to the services and what they answer. */
class UsersControllerTest {

    private static final UUID ALICE = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID BOB = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final String ASSET = "ast_0123456789ABCDEFGHJKMNPQRS";
    private static final String PROBLEM = "https://wallpaperhub.dev/problems/";

    private UserService service;
    private ProfileImages images;
    private DeletionService deletion;
    private MockMvc mvc;
    private UserEntity alice;

    @BeforeEach
    void setUp() {
        service = mock(UserService.class);
        images = mock(ProfileImages.class);
        deletion = mock(DeletionService.class);
        Problems problems = new Problems(Messages.load(JsonMapper.builder().build()));
        mvc = MockMvcBuilders.standaloneSetup(new UsersController(service, images, deletion))
                .setControllerAdvice(new ProblemExceptionHandler(problems))
                .build();
        Instant created = Instant.parse("2027-01-02T03:04:05Z");
        alice = UserEntity.create(ALICE, "alice", "alice@example.com", "Alice", "en", created);
    }

    private static Authentication caller(String subject, String... roles) {
        List<SimpleGrantedAuthority> authorities =
                Arrays.stream(roles).map(SimpleGrantedAuthority::new).toList();
        return new UsernamePasswordAuthenticationToken(subject, "n/a", authorities);
    }

    private static Authentication alice() {
        return caller(ALICE.toString());
    }

    private static Authentication admin() {
        return caller(BOB.toString(), "ROLE_ADMIN");
    }

    private static ResultActions problem(ResultActions result, int status, String slug) throws Exception {
        return result.andExpect(status().is(status))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(PROBLEM + slug));
    }

    // GET /me

    @Test
    void meIsTheProfileOfTheSubjectWithItsVersionAsTheETag() throws Exception {
        when(service.view(ALICE)).thenReturn(new UserView(7, UserResponse.of(alice)));

        mvc.perform(get("/api/v1/users/me").principal(alice()))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"7\""))
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.email").value("alice@example.com"));
    }

    @Test
    void aSubjectThatIsNotAUserIdIsNoUser() throws Exception {
        problem(mvc.perform(get("/api/v1/users/me").principal(caller("not-a-uuid"))), 404, "not-found");

        verifyNoInteractions(service);
    }

    // PATCH /me

    @Test
    void theGivenFieldsAndTheVersionOfIfMatchGoToTheService() throws Exception {
        when(service.updateProfile(eq(ALICE), any(), eq(3L))).thenReturn(alice);

        mvc.perform(patch("/api/v1/users/me")
                        .principal(alice())
                        .header("If-Match", "\"3\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Al\",\"locale\":\"de\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.username").value("alice"));

        ArgumentCaptor<UpdateProfileRequest> request = ArgumentCaptor.forClass(UpdateProfileRequest.class);
        verify(service).updateProfile(eq(ALICE), request.capture(), eq(3L));
        assertThat(request.getValue().getDisplayName()).isEqualTo("Al");
        assertThat(request.getValue().getLocale()).isEqualTo("de");
        assertThat(request.getValue().bioGiven()).isFalse();
    }

    @Test
    void aBioThatIsNullClearsTheBioAndNeedsNoVersion() throws Exception {
        when(service.updateProfile(eq(ALICE), any(), eq(null))).thenReturn(alice);

        mvc.perform(patch("/api/v1/users/me")
                        .principal(alice())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bio\":null}"))
                .andExpect(status().isOk());

        ArgumentCaptor<UpdateProfileRequest> request = ArgumentCaptor.forClass(UpdateProfileRequest.class);
        verify(service).updateProfile(eq(ALICE), request.capture(), eq(null));
        assertThat(request.getValue().bioGiven()).isTrue();
        assertThat(request.getValue().getBio()).isNull();
    }

    @Test
    void anEmptyUpdateIsRefused() throws Exception {
        var request = patch("/api/v1/users/me")
                .principal(alice())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}");

        problem(mvc.perform(request), 400, "validation-failed");

        verifyNoInteractions(service);
    }

    @Test
    void aValueThatBreaksTheRulesIsRefusedWithTheNameOfTheField() throws Exception {
        var request = patch("/api/v1/users/me")
                .principal(alice())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayName\":\"   \",\"locale\":\"fr\"}");

        ResultActions result = problem(mvc.perform(request), 400, "validation-failed");

        result.andExpect(jsonPath("$.errors.length()").value(2));

        verifyNoInteractions(service);
    }

    @Test
    void anIfMatchThatIsNotAVersionIsAConflict() throws Exception {
        var request = patch("/api/v1/users/me")
                .principal(alice())
                .header("If-Match", "abc")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"displayName\":\"Al\"}");

        problem(mvc.perform(request), 409, "conflict");

        verifyNoInteractions(service);
    }

    // PUT /me/avatar and /me/banner

    @Test
    void theAvatarIsSetWithTheTokenOfTheCallerForTheCallToMedia() throws Exception {
        when(images.set(ALICE, ImageKind.AVATAR, ASSET, 2L, "Bearer abc")).thenReturn(alice);

        mvc.perform(put("/api/v1/users/me/avatar")
                        .principal(alice())
                        .header("Authorization", "Bearer abc")
                        .header("If-Match", "\"2\"")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assetId\":\"" + ASSET + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice"));

        verify(images).set(ALICE, ImageKind.AVATAR, ASSET, 2L, "Bearer abc");
    }

    @Test
    void theBannerIsSetTheSameWay() throws Exception {
        when(images.set(ALICE, ImageKind.BANNER, ASSET, null, "Bearer abc")).thenReturn(alice);

        mvc.perform(put("/api/v1/users/me/banner")
                        .principal(alice())
                        .header("Authorization", "Bearer abc")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assetId\":\"" + ASSET + "\"}"))
                .andExpect(status().isOk());

        verify(images).set(ALICE, ImageKind.BANNER, ASSET, null, "Bearer abc");
    }

    @Test
    void anAssetIdThatIsNotOneIsRefused() throws Exception {
        var request = put("/api/v1/users/me/avatar")
                .principal(alice())
                .header("Authorization", "Bearer abc")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"assetId\":\"not-an-asset\"}");

        problem(mvc.perform(request), 400, "validation-failed");

        verifyNoInteractions(images);
    }

    // GET /{id}

    @Test
    void anotherUserIsSeenWithoutTheEmailTheLocaleAndTheStatus() throws Exception {
        when(service.view(ALICE)).thenReturn(new UserView(1, UserResponse.of(alice)));

        mvc.perform(get("/api/v1/users/" + ALICE).principal(caller(BOB.toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.username").value("alice"))
                .andExpect(jsonPath("$.displayName").value("Alice"))
                .andExpect(jsonPath("$.email").doesNotExist())
                .andExpect(jsonPath("$.locale").doesNotExist())
                .andExpect(jsonPath("$.status").doesNotExist());
    }

    @Test
    void anIdThatIsNotAUuidIsRefused() throws Exception {
        problem(mvc.perform(get("/api/v1/users/alice").principal(alice())), 400, "validation-failed");
    }

    // GET /

    private Page<UserEntity> onePage() {
        return new PageImpl<>(List.of(alice), PageRequest.of(2, 10), 21);
    }

    @Test
    void theListIsForAdminsOnly() throws Exception {
        problem(mvc.perform(get("/api/v1/users").principal(alice())), 403, "forbidden");

        verifyNoInteractions(service);
    }

    @Test
    void anAdminGetsAPageWithTheFiltersAndTheSortGivenToTheService() throws Exception {
        when(service.list(any(), any(), anyInt(), anyInt(), any())).thenReturn(onePage());

        mvc.perform(get("/api/v1/users")
                        .principal(admin())
                        .param("page", "2")
                        .param("size", "10")
                        .param("q", "ali")
                        .param("status", "SUSPENDED")
                        .param("sort", "username,asc"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].username").value("alice"))
                .andExpect(jsonPath("$.page").value(2))
                .andExpect(jsonPath("$.size").value(10))
                .andExpect(jsonPath("$.totalItems").value(21))
                .andExpect(jsonPath("$.totalPages").value(3));

        ArgumentCaptor<Sort> sort = ArgumentCaptor.forClass(Sort.class);
        verify(service).list(eq("ali"), eq(UserStatus.SUSPENDED), eq(2), eq(10), sort.capture());
        assertThat(sort.getValue().getOrderFor("username").getDirection()).isEqualTo(Sort.Direction.ASC);
    }

    @Test
    void withoutParametersTheFirstPageOfTwentyNewestFirstIsRead() throws Exception {
        when(service.list(any(), any(), anyInt(), anyInt(), any())).thenReturn(onePage());

        mvc.perform(get("/api/v1/users").principal(admin())).andExpect(status().isOk());

        ArgumentCaptor<Sort> sort = ArgumentCaptor.forClass(Sort.class);
        verify(service).list(eq(null), eq(null), eq(0), eq(20), sort.capture());
        assertThat(sort.getValue().getOrderFor("createdAt").getDirection()).isEqualTo(Sort.Direction.DESC);
    }

    @Test
    void everyWrongParameterIsNamed() throws Exception {
        var request = get("/api/v1/users")
                .principal(admin())
                .param("page", "-1")
                .param("size", "0")
                .param("q", "x".repeat(101));

        ResultActions result = problem(mvc.perform(request), 400, "validation-failed");

        result.andExpect(jsonPath("$.errors.length()").value(3));

        verify(service, never()).list(any(), any(), anyInt(), anyInt(), any());
    }

    @Test
    void aSizeOverTheLimitAndASortThatIsNotAllowedAreRefused() throws Exception {
        var tooLarge = get("/api/v1/users").principal(admin()).param("size", "101");
        var badSort = get("/api/v1/users").principal(admin()).param("sort", "email,asc");

        problem(mvc.perform(tooLarge), 400, "validation-failed");
        problem(mvc.perform(badSort), 400, "validation-failed");
    }

    @Test
    void aStatusThatDoesNotExistListsTheOnesThatDo() throws Exception {
        var request = get("/api/v1/users").principal(admin()).param("status", "BOGUS");

        ResultActions result = problem(mvc.perform(request), 400, "validation-failed");

        result.andExpect(jsonPath("$.errors[0].message").value(containsString("ACTIVE, SUSPENDED")));
    }

    // DELETE /{id}

    @Test
    void aUserDeletesHimselfAndTheServiceKnowsWhoAsksAndThatHeIsNoAdmin() throws Exception {
        mvc.perform(delete("/api/v1/users/" + ALICE).principal(alice())).andExpect(status().isNoContent());

        verify(deletion).delete(ALICE, ALICE, false);
    }

    @Test
    void anAdminDeletesAnotherUser() throws Exception {
        mvc.perform(delete("/api/v1/users/" + ALICE).principal(admin())).andExpect(status().isNoContent());

        verify(deletion).delete(ALICE, BOB, true);
    }

    @Test
    void aCallerThatIsNoUserCannotDelete() throws Exception {
        problem(mvc.perform(delete("/api/v1/users/" + ALICE).principal(caller("not-a-uuid"))), 404, "not-found");

        verifyNoInteractions(deletion);
    }
}
