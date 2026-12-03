package io.agentscope.dataagent.dataset;

import io.agentscope.dataagent.web.persistence.jpa.DatasetGroupRepository;
import io.agentscope.dataagent.web.persistence.jpa.KnowledgeBaseGrantAuditEntity;
import jakarta.persistence.EntityManager;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PublicKnowledgeBaseService {
    private final KnowledgeBaseAccessService access;
    private final DatasetGroupRepository groups;
    private final EntityManager em;
    private final MdlCatalog catalog;

    public PublicKnowledgeBaseService(
            KnowledgeBaseAccessService access,
            DatasetGroupRepository groups,
            EntityManager em,
            MdlCatalog catalog) {
        this.access = access;
        this.groups = groups;
        this.em = em;
        this.catalog = catalog;
    }

    public void requireAdmin(String actor) {
        if (!access.isAdmin(actor)) throw new DatasetException("仅全局管理员可配置公共知识库", 403);
    }

    public record Item(
            String id,
            String name,
            int publishedVersion,
            boolean publicQuery,
            boolean example,
            boolean pinned) {}

    public record Page(java.util.List<Item> items, long total, int page) {}

    public Page list(String actor, String search, int page) {
        requireAdmin(actor);
        var found = access.page(actor, page, 20, search, "name", false);
        return new Page(
                found.stream()
                        .map(
                                g ->
                                        new Item(
                                                g.getId(),
                                                g.getName(),
                                                g.getMdlVersion(),
                                                g.isPublicQuery(),
                                                g.isExampleKnowledgeBase(),
                                                g.isAdminQueryPinned()))
                        .toList(),
                found.getTotalElements(),
                page);
    }

    @Transactional
    public void set(String actor, String id, boolean enabled) {
        requireAdmin(actor);
        var group =
                groups.findByIdForUpdate(id).orElseThrow(() -> new DatasetException("知识库不存在", 404));
        access.requireManage(actor, id);
        if (enabled && group.getMdlVersion() < 1)
            throw new DatasetException("请先发布模型，再设为全员可使用", 409);
        if (group.isPublicQuery() == enabled) return;
        em.persist(
                new KnowledgeBaseGrantAuditEntity(
                        id,
                        "*",
                        actor,
                        group.isPublicQuery() ? "QUERY" : null,
                        enabled ? "QUERY" : null));
        group.setPublicQuery(enabled);
        groups.save(group);
    }

    @Transactional
    public void setExample(String actor, String id, boolean example) {
        requireAdmin(actor);
        access.requireManage(actor, id);
        groups.setExampleKnowledgeBase(id, example);
    }

    @Transactional
    public void setPinned(String actor, String id, boolean pinned) {
        requireAdmin(actor);
        var group = access.requireManage(actor, id);
        if (!pinned) {
            groups.clearAdminQueryPin(id);
            return;
        }
        if (group.isExampleKnowledgeBase()) throw new DatasetException("示例知识库不能置顶到管理员问数", 409);
        access.requireQuery(actor, id);
        if (group.getMdlVersion() <= 0 || group.isModelingPending() || catalog.load(id).isEmpty())
            throw new DatasetException("知识库须发布并可问数后才能置顶", 409);
        if (group.isAdminQueryPinned()) return;
        groups.clearOtherAdminQueryPins(id);
        try {
            if (groups.setAdminQueryPin(id, (byte) 1) != 1)
                throw new DatasetException("知识库已变更，请刷新列表后重试", 409);
        } catch (DataIntegrityViolationException e) {
            throw new DatasetException("置顶已被其他管理员更新，请刷新列表后重试", 409);
        }
    }
}
