package com.fragpicker.knowledge.tool;

import com.fragpicker.knowledge.similarity.SimilarKnowledgeReader;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.knowledge.search.SearchService;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("database")
public class HistoryToolFactory {
    private final com.fragpicker.knowledge.claim.SavedClaimComparisonReader comparisons;
    private final com.fragpicker.knowledge.graph.GraphReadService graph;
    private final SimilarKnowledgeReader similar;
    private final com.fragpicker.learning.plan.LearningPlanToolReader plans;
    private final com.fragpicker.learning.report.PeriodicReportToolReader reports;
    private final com.fragpicker.knowledge.search.ImageSearchService images;
    private final SearchService search;
    private final com.fragpicker.knowledge.search.ToolKnowledgeSearch unified;
    private final com.fragpicker.learning.report.LearningProgressToolReader progress;
    private final com.fragpicker.review.chat.ReviewQuestionsReader reviewQuestions;
    private final ObjectMapper json;
    private final com.fragpicker.digest.DigestReadService digests;
    public HistoryToolFactory(SearchService search, ObjectMapper json, com.fragpicker.digest.DigestReadService digests, SimilarKnowledgeReader similar, com.fragpicker.knowledge.graph.GraphReadService graph) {
        this(search,json,digests,similar,graph,null);
    }
    public HistoryToolFactory(SearchService search,ObjectMapper json,com.fragpicker.digest.DigestReadService digests,SimilarKnowledgeReader similar,
        com.fragpicker.knowledge.graph.GraphReadService graph,com.fragpicker.knowledge.claim.SavedClaimComparisonReader comparisons) {
        this(search,json,digests,similar,graph,comparisons,null);
    }
    public HistoryToolFactory(SearchService search,ObjectMapper json,com.fragpicker.digest.DigestReadService digests,SimilarKnowledgeReader similar,
        com.fragpicker.knowledge.graph.GraphReadService graph,com.fragpicker.knowledge.claim.SavedClaimComparisonReader comparisons,
        com.fragpicker.learning.plan.LearningPlanToolReader plans) {
        this(search,json,digests,similar,graph,comparisons,plans,null);
    }
    public HistoryToolFactory(SearchService search,ObjectMapper json,com.fragpicker.digest.DigestReadService digests,SimilarKnowledgeReader similar,
        com.fragpicker.knowledge.graph.GraphReadService graph,com.fragpicker.knowledge.claim.SavedClaimComparisonReader comparisons,
        com.fragpicker.learning.plan.LearningPlanToolReader plans,com.fragpicker.learning.report.PeriodicReportToolReader reports) {
        this(search,json,digests,similar,graph,comparisons,plans,reports,null);
    }
    public HistoryToolFactory(SearchService search,ObjectMapper json,com.fragpicker.digest.DigestReadService digests,SimilarKnowledgeReader similar,
        com.fragpicker.knowledge.graph.GraphReadService graph,com.fragpicker.knowledge.claim.SavedClaimComparisonReader comparisons,
        com.fragpicker.learning.plan.LearningPlanToolReader plans,com.fragpicker.learning.report.PeriodicReportToolReader reports,
        com.fragpicker.knowledge.search.ImageSearchService images) {
        this(search,json,digests,similar,graph,comparisons,plans,reports,images,null);
    }
    public HistoryToolFactory(SearchService search,ObjectMapper json,com.fragpicker.digest.DigestReadService digests,SimilarKnowledgeReader similar,
        com.fragpicker.knowledge.graph.GraphReadService graph,com.fragpicker.knowledge.claim.SavedClaimComparisonReader comparisons,
        com.fragpicker.learning.plan.LearningPlanToolReader plans,com.fragpicker.learning.report.PeriodicReportToolReader reports,
        com.fragpicker.knowledge.search.ImageSearchService images,com.fragpicker.knowledge.search.ToolKnowledgeSearch unified) {
        this(search,json,digests,similar,graph,comparisons,plans,reports,images,unified,null);
    }
    public HistoryToolFactory(SearchService search,ObjectMapper json,com.fragpicker.digest.DigestReadService digests,SimilarKnowledgeReader similar,
        com.fragpicker.knowledge.graph.GraphReadService graph,com.fragpicker.knowledge.claim.SavedClaimComparisonReader comparisons,
        com.fragpicker.learning.plan.LearningPlanToolReader plans,com.fragpicker.learning.report.PeriodicReportToolReader reports,
        com.fragpicker.knowledge.search.ImageSearchService images,com.fragpicker.knowledge.search.ToolKnowledgeSearch unified,
        com.fragpicker.learning.report.LearningProgressToolReader progress) {
        this(search,json,digests,similar,graph,comparisons,plans,reports,images,unified,progress,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public HistoryToolFactory(SearchService search,ObjectMapper json,com.fragpicker.digest.DigestReadService digests,SimilarKnowledgeReader similar,
        com.fragpicker.knowledge.graph.GraphReadService graph,com.fragpicker.knowledge.claim.SavedClaimComparisonReader comparisons,
        com.fragpicker.learning.plan.LearningPlanToolReader plans,com.fragpicker.learning.report.PeriodicReportToolReader reports,
        com.fragpicker.knowledge.search.ImageSearchService images,com.fragpicker.knowledge.search.ToolKnowledgeSearch unified,
        com.fragpicker.learning.report.LearningProgressToolReader progress,com.fragpicker.review.chat.ReviewQuestionsReader reviewQuestions) {
        this.reviewQuestions=reviewQuestions;
        this.progress=progress;
        this.unified=unified;
        this.images=images;
        this.reports=reports;
        this.plans=plans;
        this.comparisons=comparisons;
        this.graph=graph;
        this.similar = similar;
        this.search = search;
        this.json = json;
        this.digests = digests;
    }
    /** Bind once per authenticated conversation turn. Never share an instance between users/turns. */
    public HistorySearchTool bind(CurrentUser user) {
        if (user == null || user.id() == null || user.id() < 1) throw new IllegalArgumentException("Missing authenticated tool owner");
        return new HistorySearchTool(user.id(), search, json, digests, similar, graph, comparisons, plans, reports, images, unified, progress,reviewQuestions);
    }
}
