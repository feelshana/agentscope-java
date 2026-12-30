package io.agentscope.dataagent.web.api;

import io.agentscope.dataagent.dataset.CaliberService;
import io.agentscope.dataagent.dataset.DatasetException;
import io.agentscope.dataagent.dataset.DimensionDictionaryService;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/**
 * Caliber lists of one knowledge base (spec149). {@link CaliberService} requires MANAGE, so
 * query-only users never see draft calibers; review and verdicts are a person's own clicks.
 */
@RestController
@RequestMapping("/api/dataset-groups/{groupId}/calibers")
public class CaliberController {
    private final CaliberService calibers;
    private final DimensionDictionaryService dictionaries;

    public CaliberController(CaliberService calibers, DimensionDictionaryService dictionaries) {
        this.calibers = calibers;
        this.dictionaries = dictionaries;
    }

    public record RowsRequest(String listPath, List<CaliberService.RowChange> changes) {}

    /**
     * spec163 A4: creates, changes, renames, deletes or batch-creates calibers from the caliber
     * page; the rows saved count as reviewed by this person.
     */
    @PostMapping("/rows")
    public Mono<CaliberService.Table> saveRows(
            @PathVariable String groupId, @RequestBody RowsRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> calibers.saveRows(userId, groupId, req.listPath(), req.changes()));
    }

    /** spec163 A3/A4: the dimensions tab of a caliber list (roles, sampled values, aliases). */
    @GetMapping("/dimensions")
    public Mono<DimensionDictionaryService.View> dimensions(
            @PathVariable String groupId, @RequestParam String listPath, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> dictionaries.view(userId, groupId, listPath));
    }

    public record DimensionsRequest(
            String listPath, List<DimensionDictionaryService.ColumnSetting> columns) {}

    /** spec163 A3: saves a person's dictionary; a draft until the knowledge base is published. */
    @PutMapping("/dimensions")
    public Mono<DimensionDictionaryService.View> saveDimensions(
            @PathVariable String groupId, @RequestBody DimensionsRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> dictionaries.save(userId, groupId, req.listPath(), req.columns()));
    }

    /** {@code lookup} null switches the table back to its calibers. */
    public record LookupRequest(
            String listPath, io.agentscope.dataagent.dataset.CaliberList.Lookup lookup) {}

    /** spec165: a person's switch to locating rows by the user's own words. */
    @PutMapping("/lookup")
    public Mono<CaliberService.Table> saveLookup(
            @PathVariable String groupId, @RequestBody LookupRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> calibers.saveLookup(userId, groupId, req.listPath(), req.lookup()));
    }

    /** spec180: reads the type of every table not read before. */
    @PostMapping("/mix/detect")
    public Mono<List<CaliberService.Table>> detectMix(
            @PathVariable String groupId, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> calibers.detectMix(userId, groupId));
    }

    /** {@code combine}: answer by value combinations; false keeps the table's current type. */
    public record MixRequest(String listPath, boolean combine) {}

    /** spec180: a person decides how a table mixing summary and detail rows is answered. */
    @PutMapping("/mix")
    public Mono<CaliberService.Table> saveMix(
            @PathVariable String groupId, @RequestBody MixRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(
                () ->
                        req.combine()
                                ? calibers.combine(userId, groupId, req.listPath())
                                : calibers.keepMix(userId, groupId, req.listPath(), true));
    }

    public record SampleRequest(String listPath, String column) {}

    /** spec164: samples one column on a single day (the day before yesterday or latest month). */
    @PostMapping("/dimensions/sample")
    public Mono<DimensionDictionaryService.View> sample(
            @PathVariable String groupId, @RequestBody SampleRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> dictionaries.sample(userId, groupId, req.listPath(), req.column()));
    }

    public record ChainsRequest(String listPath) {}

    /** spec164: samples the saved hierarchies' value combinations again. */
    @PostMapping("/dimensions/chains/sample")
    public Mono<DimensionDictionaryService.View> sampleChains(
            @PathVariable String groupId, @RequestBody ChainsRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> dictionaries.resampleChains(userId, groupId, req.listPath()));
    }

    public record ReviewRequest(String listPath, boolean scenario, List<String> calibers) {}

    public record VerifyRequest(String listPath, List<String> calibers) {}

    public record VerdictRequest(String listPath, Map<String, String> verdicts) {}

    public record EditRequest(String listPath, String name, CaliberService.RowEdit row) {}

    /** {@code keep}: {@code document} or {@code current}. */
    public record ConflictRequest(String listPath, String caliber, String keep) {}

    @PostMapping("/conflict")
    public Mono<CaliberService.Table> resolveConflict(
            @PathVariable String groupId, @RequestBody ConflictRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(
                () ->
                        calibers.resolveConflict(
                                userId, groupId, req.listPath(), req.caliber(), req.keep()));
    }

    @GetMapping
    public Mono<List<CaliberService.Table>> overview(
            @PathVariable String groupId, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> calibers.overview(userId, groupId));
    }

    /** The published table catalog as the model reads it, for the rules page. */
    @GetMapping("/catalog")
    public Mono<CaliberService.QueryCatalog> catalog(
            @PathVariable String groupId, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> calibers.queryCatalog(userId, groupId));
    }

    public record TableText(String text) {}

    /** The published description of one catalog table, as {@code open_table} returns it. */
    @GetMapping("/catalog/table")
    public Mono<TableText> catalogTable(
            @PathVariable String groupId, @RequestParam String name, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> new TableText(calibers.queryTable(userId, groupId, name)));
    }

    @PostMapping("/review")
    public Mono<CaliberService.Table> review(
            @PathVariable String groupId, @RequestBody ReviewRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(
                () ->
                        calibers.review(
                                userId, groupId, req.listPath(), req.scenario(), req.calibers()));
    }

    @PostMapping("/verify")
    public Mono<List<CaliberService.Check>> verify(
            @PathVariable String groupId, @RequestBody VerifyRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> calibers.verify(userId, groupId, req.listPath(), req.calibers()));
    }

    @PostMapping("/verdict")
    public Mono<CaliberService.Table> verdict(
            @PathVariable String groupId, @RequestBody VerdictRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(() -> calibers.verdict(userId, groupId, req.listPath(), req.verdicts()));
    }

    /** spec153 P1.5: a person edits one caliber from the review page. */
    @PostMapping("/row")
    public Mono<CaliberService.Table> edit(
            @PathVariable String groupId, @RequestBody EditRequest req, Authentication auth) {
        String userId = (String) auth.getPrincipal();
        return blocking(
                () -> calibers.edit(userId, groupId, req.listPath(), req.name(), req.row()));
    }

    private static <T> Mono<T> blocking(Callable<T> call) {
        return Mono.fromCallable(call)
                .subscribeOn(Schedulers.boundedElastic())
                .onErrorMap(
                        DatasetException.class,
                        e ->
                                new ResponseStatusException(
                                        HttpStatus.valueOf(e.status()), e.getMessage(), e));
    }
}
