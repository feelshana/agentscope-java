package io.agentscope.dataagent.dataset;

import io.agentscope.dataagent.web.auth.UserStore;
import io.agentscope.dataagent.web.auth.UserStore.UserRecord;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupEntity;
import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.KnowledgeBaseGrantRepository;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;

/** Caller identity is never replaced by the KB owner; resolve the owner only after ACL checks. */
@Service
public class KnowledgeBaseAccessService {
    public enum Role {
        QUERY,
        MANAGE
    }

    public enum Listing {
        GENERAL,
        LIBRARY,
        CHAT
    }

    private final DatasetGroupRepository groups;
    private final KnowledgeBaseGrantRepository grants;
    private final UserStore users;
    private final KnowledgeBaseOperations operations;
    private final IamGroupAuthorization iam;

    public KnowledgeBaseAccessService(
            DatasetGroupRepository groups,
            KnowledgeBaseGrantRepository grants,
            UserStore users,
            KnowledgeBaseOperations operations,
            IamGroupAuthorization iam) {
        this.groups = groups;
        this.grants = grants;
        this.users = users;
        this.operations = operations;
        this.iam = iam;
    }

    public boolean isAdmin(String userId) {
        return users.findById(userId).map(u -> u.hasRole("admin")).orElse(false);
    }

    public void requireUser(String userId) {
        requireIdentity(userId);
    }

    private UserRecord requireIdentity(String userId) {
        if (userId == null) throw new DatasetException("用户不存在", 401);
        return users.findById(userId).orElseThrow(() -> new DatasetException("用户不存在", 401));
    }

    public Role role(String userId, DatasetGroupEntity group) {
        var user = users.findById(userId);
        if (user.isEmpty()) return null;
        if (group.getOwnerId().equals(userId) || user.get().hasRole("admin")) return Role.MANAGE;
        Role direct =
                grants.findByGroupIdAndUserId(group.getId(), userId)
                        .map(g -> Role.valueOf(g.getRole()))
                        .orElse(group.isPublicQuery() ? Role.QUERY : null);
        if (direct == Role.MANAGE) return direct;
        Role inherited =
                iam.roles(user.get().username(), List.of(group.getId())).get(group.getId());
        return inherited == null ? direct : strongest(direct, inherited);
    }

    private static Role strongest(Role left, Role right) {
        return left == Role.MANAGE || right == Role.MANAGE ? Role.MANAGE : Role.QUERY;
    }

    public DatasetGroupEntity requireQuery(String userId, String groupId) {
        return require(userId, groupId, false, true);
    }

    public DatasetGroupEntity requireManage(String userId, String groupId) {
        return require(userId, groupId, true, true);
    }

    /** Allows managers to retry pending deletion without reopening any data operation. */
    public DatasetGroupEntity requireManageForDeletion(String userId, String groupId) {
        return require(userId, groupId, true, false);
    }

    private DatasetGroupEntity require(
            String userId, String groupId, boolean manage, boolean active) {
        DatasetGroupEntity group =
                groups.findById(groupId == null ? "" : groupId)
                        .orElseThrow(() -> new DatasetException("知识库不存在或未授权", 404));
        Role role = role(userId, group);
        if (role == null) throw new DatasetException("知识库不存在或未授权", 404);
        if (manage && role != Role.MANAGE) throw new DatasetException("需要知识库管理权限", 403);
        if (active) operations.requireActive(groupId);
        if (active && !manage) operations.requireQueryReady(groupId);
        return group;
    }

    public Page<DatasetGroupEntity> page(
            String userId, int page, int size, String search, String sort, boolean manageOnly) {
        return page(userId, page, size, search, sort, manageOnly, false);
    }

    public Page<DatasetGroupEntity> page(
            String userId,
            int page,
            int size,
            String search,
            String sort,
            boolean manageOnly,
            boolean activeOnly) {
        return page(
                userId, page, size, search, sort, manageOnly, activeOnly, Listing.GENERAL, false);
    }

    public Page<DatasetGroupEntity> page(
            String userId,
            int page,
            int size,
            String search,
            String sort,
            boolean manageOnly,
            boolean activeOnly,
            Listing listing,
            boolean includeExamples) {
        UserRecord user = requireIdentity(userId);
        if (page < 0 || size < 1 || size > 100)
            throw new DatasetException("分页参数无效，size 为 1-100", 400);
        String term = search == null ? "" : search.trim();
        if (term.length() > 100) throw new DatasetException("搜索内容最多 100 字", 400);
        String normalizedSearch = term.toLowerCase(Locale.ROOT);
        boolean admin = user.hasRole("admin");
        boolean chat = listing == Listing.CHAT;
        boolean excludeExamples = admin && (chat || listing == Listing.LIBRARY && !includeExamples);
        Sort ordering;
        if (chat || "updated".equals(sort)) ordering = Sort.by("updatedAt").descending();
        else if ("name".equals(sort)) ordering = Sort.by("name");
        else if (listing == Listing.LIBRARY && "visits".equals(sort))
            ordering = Sort.by("chatCount", "createdAt").descending();
        else ordering = Sort.by("createdAt").descending();
        if (admin
                && chat
                && groups.findQueryableAdminPin()
                        .filter(g -> !operations.deletionPending(g.getId()))
                        .isPresent()) {
            ordering = Sort.by("adminQueryPin").descending().and(ordering);
        }
        var paging = PageRequest.of(page, size, ordering.and(Sort.by("id")));
        return accessiblePage(
                user, manageOnly, normalizedSearch, false, activeOnly, excludeExamples, paging);
    }

    /** The default for new chat prefers the pin within the caller's queryable candidates. */
    public Page<DatasetGroupEntity> publishedPage(String userId, int page) {
        UserRecord user = requireIdentity(userId);
        return accessiblePage(
                user,
                false,
                "",
                true,
                false,
                user.hasRole("admin"),
                PageRequest.of(
                        page,
                        20,
                        Sort.by("adminQueryPin", "updatedAt").descending().and(Sort.by("id"))));
    }

    private Page<DatasetGroupEntity> accessiblePage(
            UserRecord user,
            boolean manageOnly,
            String search,
            boolean publishedOnly,
            boolean activeOnly,
            boolean excludeExamples,
            Pageable paging) {
        if (user.hasRole("admin")) {
            return groups.findAdminTopics(
                    search, publishedOnly, activeOnly, excludeExamples, paging);
        }
        List<String> iamTopicIds =
                iam.roles(user.username()).entrySet().stream()
                        .filter(entry -> !manageOnly || entry.getValue() == Role.MANAGE)
                        .map(Map.Entry::getKey)
                        .toList();
        if (iamTopicIds.isEmpty()) {
            return groups.findPersonalTopics(
                    user.userId(),
                    manageOnly,
                    search,
                    publishedOnly,
                    activeOnly,
                    excludeExamples,
                    paging);
        }
        return groups.findPersonalAndIamTopics(
                user.userId(),
                manageOnly,
                search,
                publishedOnly,
                activeOnly,
                excludeExamples,
                iamTopicIds,
                paging);
    }

    public List<DatasetGroupEntity> visible(String userId, List<String> selected) {
        if (selected != null) {
            return selected.stream().distinct().map(id -> requireQuery(userId, id)).toList();
        }
        List<DatasetGroupEntity> result = new ArrayList<>();
        int page = 0;
        Page<DatasetGroupEntity> batch;
        do {
            batch = page(userId, page++, 100, "", "date", false);
            batch.getContent().stream()
                    .filter(g -> !operations.deletionPending(g.getId()))
                    .forEach(result::add);
        } while (batch.hasNext());
        return List.copyOf(result);
    }

    /** Batch lookups for a list page, avoiding a grant query per card. */
    public Map<String, Role> roles(String userId, List<DatasetGroupEntity> page) {
        Map<String, Role> result = new HashMap<>();
        if (page.isEmpty()) return result;
        var user = users.findById(userId);
        if (user.isEmpty()) return result;
        if (user.get().hasRole("admin")) {
            page.forEach(g -> result.put(g.getId(), Role.MANAGE));
            return result;
        }
        var ids = page.stream().map(DatasetGroupEntity::getId).toList();
        grants.findByUserIdAndGroupIdIn(userId, ids)
                .forEach(g -> result.put(g.getGroupId(), Role.valueOf(g.getRole())));
        iam.roles(user.get().username(), ids)
                .forEach(
                        (id, role) ->
                                result.merge(id, role, KnowledgeBaseAccessService::strongest));
        page.stream()
                .filter(g -> userId.equals(g.getOwnerId()))
                .forEach(g -> result.put(g.getId(), Role.MANAGE));
        page.stream()
                .filter(DatasetGroupEntity::isPublicQuery)
                .forEach(g -> result.putIfAbsent(g.getId(), Role.QUERY));
        return result;
    }
}
