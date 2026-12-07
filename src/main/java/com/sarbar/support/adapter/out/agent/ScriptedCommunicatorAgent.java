package com.sarbar.support.adapter.out.agent;

import com.sarbar.support.domain.model.CasePost;
import com.sarbar.support.domain.model.DecisionType;
import com.sarbar.support.domain.model.PostAuthor;
import com.sarbar.support.domain.model.PostType;
import com.sarbar.support.domain.port.out.CommunicatorAgent;
import com.sarbar.support.domain.record.Decision;
import com.sarbar.support.domain.record.post.HandoffBriefContent;
import com.sarbar.support.domain.record.post.ProblemContent;
import com.sarbar.support.domain.record.post.ReplyContent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

@Component
@Profile("scripted")
public class ScriptedCommunicatorAgent implements CommunicatorAgent {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Override
  public List<CasePost> compose(List<CasePost> boardView, Decision decision) {
    Long caseId = boardView.getFirst().caseId();
    String issues = describeProblems(boardView);
    String message =
        switch (decision.type()) {
          case EXECUTE ->
              "Regarding "
                  + issues
                  + ": this has been resolved and the approved actions have been applied to your order. You should see the changes reflected shortly.";
          case ESCALATE ->
              "Regarding "
                  + issues
                  + ": your case has been escalated to a senior support specialist who will review it personally. You will hear from them within 24 hours.";
          case ASK ->
              "Regarding "
                  + issues
                  + ": we need a bit more information to resolve your issue. Could you please provide additional details?";
          case DENY ->
              "Regarding "
                  + issues
                  + ": after reviewing your case, we are unable to process this request. Please contact us if you have additional information.";
        };

    List<CasePost> posts = new ArrayList<>();
    posts.add(makePost(caseId, PostType.REPLY, new ReplyContent(message)));
    if (decision.type() == DecisionType.ESCALATE) {
      HandoffBriefContent brief =
          new HandoffBriefContent(
              "Problems: " + issues,
              decision.explanation() != null
                  ? decision.explanation()
                  : "Escalated for human review",
              List.of(),
              "Review the case and decide on the resolution");
      posts.add(makePost(caseId, PostType.HANDOFF_BRIEF, brief));
    }
    return posts;
  }

  private CasePost makePost(Long caseId, PostType type, Object content) {
    return new CasePost(
        null,
        caseId,
        PostAuthor.COMMUNICATOR,
        type,
        toJson(content),
        List.of(),
        null,
        Instant.now());
  }

  private String describeProblems(List<CasePost> boardView) {
    String issues =
        boardView.stream()
            .filter(p -> p.type() == PostType.PROBLEM)
            .map(p -> parse(p, ProblemContent.class).type().name().toLowerCase().replace('_', ' '))
            .distinct()
            .collect(Collectors.joining(", "));
    return issues.isEmpty() ? "your request" : issues;
  }

  private ProblemContent parse(CasePost post, Class<ProblemContent> type) {
    try {
      return MAPPER.readValue(post.contentJson(), type);
    } catch (JacksonException e) {
      throw new IllegalStateException("Failed to parse post " + post.id(), e);
    }
  }

  private String toJson(Object obj) {
    try {
      return MAPPER.writeValueAsString(obj);
    } catch (JacksonException e) {
      throw new IllegalStateException("Failed to serialize", e);
    }
  }
}
