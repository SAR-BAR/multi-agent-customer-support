package com.sarbar.support.domain.service;

import com.sarbar.support.domain.model.CasePost;
import com.sarbar.support.domain.model.PostAuthor;
import com.sarbar.support.domain.model.PostType;
import com.sarbar.support.domain.model.ProblemType;
import com.sarbar.support.domain.record.NextAction;
import com.sarbar.support.domain.record.NextAction.Actor;
import com.sarbar.support.domain.record.post.ChallengeContent;
import com.sarbar.support.domain.record.post.EvidenceReplyContent;
import com.sarbar.support.domain.record.post.HandoffContent;
import com.sarbar.support.domain.record.post.ProblemContent;
import com.sarbar.support.domain.record.post.ProposalContent;
import com.sarbar.support.domain.record.post.VerdictContent;
import com.sarbar.support.domain.record.post.WithdrawalContent;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;


public class Referee {

  static final int MAX_TURNS = 20;
  static final int MAX_CHALLENGE_ROUNDS = 2;
  static final int MAX_HANDOFFS = 1;

  private static final ObjectMapper MAPPER = new ObjectMapper();

  public NextAction decideNext(List<CasePost> board) {
    return decideNext(board, Set.of());
  }
  
  public NextAction decideNext(List<CasePost> board, Set<Long> reacted) {
    if (board.isEmpty()) {
      return new NextAction(Actor.ESCALATE, List.of(), "Empty board");
    }

    if (countAgentTurns(board) >= MAX_TURNS) {
      return new NextAction(
          Actor.ESCALATE, List.of(), "Max agent turns reached (" + MAX_TURNS + ")");
    }

    if (board.stream().filter(p -> p.type() == PostType.HANDOFF).count() > MAX_HANDOFFS) {
      return new NextAction(Actor.ESCALATE, List.of(), "Max handoffs exceeded (" + MAX_HANDOFFS + ")");
    }

    NextAction challengeLimit = challengeLimitBreached(board);
    if (challengeLimit != null) {
      return challengeLimit;
    }

    NextAction tail = tailTransition(board);
    if (tail != null) {
      return tail;
    }

    Candidate specialist = specialistAgenda(board, reacted);
    if (specialist != null) {
      return new NextAction(
          specialist.actor(), List.of(specialist.post().id()), specialist.reason());
    }

    CasePost riskTarget = riskAgenda(board);
    if (riskTarget != null) {
      return new NextAction(
          Actor.RISK, List.of(riskTarget.id()), "Money proposal awaiting Risk review");
    }

    return quietBoard(board);
  }

  /** The deterministic tail after the board has produced a decision. */
  private NextAction tailTransition(List<CasePost> board) {
    boolean hasReply =
        board.stream().anyMatch(p -> p.type() == PostType.REPLY || p.type() == PostType.HANDOFF_BRIEF);
    if (hasReply) {
      return new NextAction(Actor.DONE, List.of(), "Case complete");
    }
    boolean decided =
        board.stream()
            .anyMatch(
                p ->
                    p.type() == PostType.DECISION
                        || p.type() == PostType.ESCALATED
                        || p.type() == PostType.HUMAN_DECISION);
    if (decided) {
      return new NextAction(Actor.COMMUNICATOR, List.of(), "Decision made, Communicator drafts reply");
    }
    return null;
  }

  private Candidate specialistAgenda(List<CasePost> board, Set<Long> reacted) {
    List<Candidate> waiting = new ArrayList<>();

    for (CasePost problem : postsOfType(board, PostType.PROBLEM)) {
      ProblemType type = parseContent(problem, ProblemContent.class).type();
      if (type == ProblemType.ORDER_STATUS) {
        continue;
      }
      if (reacted.contains(problem.id())
          || hasActiveProposalOfType(board, type)
          || hasWithdrawnProposalOfType(board, type)
          || hasHandoffOfType(board, type)) {
        continue;
      }
      waiting.add(new Candidate(ownerActor(type), problem, "Uncovered problem routed to specialist"));
    }

    for (CasePost handoff : postsOfType(board, PostType.HANDOFF)) {
      HandoffContent content = parseContent(handoff, HandoffContent.class);
      if (reacted.contains(handoff.id()) || hasActiveProposalOfType(board, content.problemType())) {
        continue;
      }
      waiting.add(new Candidate(actorFor(content.targetSpecialist()), handoff, "Handoff awaiting specialist"));
    }

    for (CasePost challenge : postsOfType(board, PostType.CHALLENGE)) {
      Long proposalId = parseContent(challenge, ChallengeContent.class).proposalPostId();
      CasePost proposal = findById(board, proposalId);
      if (proposal == null
          || reacted.contains(challenge.id())
          || isWithdrawn(board, proposalId)
          || hasEvidenceReplyFor(board, challenge.id())) {
        continue;
      }
      waiting.add(new Candidate(actorFor(proposal.author()), challenge, "Challenge needs specialist response"));
    }

    return waiting.stream().min(Comparator.comparing(c -> c.post().id())).orElse(null);
  }

  private CasePost riskAgenda(List<CasePost> board) {
    return postsOfType(board, PostType.PROPOSAL).stream()
        .filter(p -> !isWithdrawn(board, p.id()))
        .filter(p -> parseContent(p, ProposalContent.class).involvesMoney())
        .filter(p -> !hasVerdict(board, p.id()))
        .filter(p -> latestChallengeAnswered(board, p.id()))
        .min(Comparator.comparing(CasePost::id))
        .orElse(null);
  }

  private NextAction quietBoard(List<CasePost> board) {
    List<CasePost> problems = postsOfType(board, PostType.PROBLEM);
    if (problems.isEmpty()) {
      return new NextAction(Actor.ESCALATE, List.of(), "No problems on the board");
    }

    List<CasePost> nonOrderStatus =
        problems.stream()
            .filter(p -> parseContent(p, ProblemContent.class).type() != ProblemType.ORDER_STATUS)
            .toList();
    if (nonOrderStatus.isEmpty()) {
      return new NextAction(
          Actor.DECISION_ENGINE, problems.stream().map(CasePost::id).toList(), "All problems are ORDER_STATUS");
    }

    for (CasePost problem : nonOrderStatus) {
      ProblemType type = parseContent(problem, ProblemContent.class).type();
      if (!hasActiveProposalOfType(board, type)) {
        return new NextAction(
            Actor.ESCALATE, List.of(problem.id()), "Problem left uncovered when board went quiet");
      }
    }

    List<Long> activeProposalIds =
        postsOfType(board, PostType.PROPOSAL).stream()
            .filter(p -> !isWithdrawn(board, p.id()))
            .map(CasePost::id)
            .toList();
    return new NextAction(
        Actor.DECISION_ENGINE, activeProposalIds, "All problems covered, money proposals reviewed");
  }

  private NextAction challengeLimitBreached(List<CasePost> board) {
    for (CasePost proposal : postsOfType(board, PostType.PROPOSAL)) {
      if (challengeRoundsForProposal(board, proposal.id()) > MAX_CHALLENGE_ROUNDS) {
        return new NextAction(
            Actor.ESCALATE, List.of(proposal.id()), "Max challenge rounds exceeded (" + MAX_CHALLENGE_ROUNDS + ")");
      }
    }
    return null;
  }

  private boolean latestChallengeAnswered(List<CasePost> board, Long proposalId) {
    List<CasePost> challenges =
        postsOfType(board, PostType.CHALLENGE).stream()
            .filter(c -> parseContent(c, ChallengeContent.class).proposalPostId().equals(proposalId))
            .toList();
    if (challenges.isEmpty()) {
      return true;
    }
    CasePost latest = challenges.stream().max(Comparator.comparing(CasePost::id)).orElseThrow();
    return hasEvidenceReplyFor(board, latest.id());
  }

  private boolean hasEvidenceReplyFor(List<CasePost> board, Long challengeId) {
    return postsOfType(board, PostType.EVIDENCE_REPLY).stream()
        .anyMatch(r -> parseContent(r, EvidenceReplyContent.class).challengePostId().equals(challengeId));
  }

  private boolean hasActiveProposalOfType(List<CasePost> board, ProblemType type) {
    return postsOfType(board, PostType.PROPOSAL).stream()
        .filter(p -> parseContent(p, ProposalContent.class).problemType() == type)
        .anyMatch(p -> !isWithdrawn(board, p.id()));
  }

  private boolean hasWithdrawnProposalOfType(List<CasePost> board, ProblemType type) {
    return postsOfType(board, PostType.PROPOSAL).stream()
        .filter(p -> parseContent(p, ProposalContent.class).problemType() == type)
        .anyMatch(p -> isWithdrawn(board, p.id()));
  }

  private boolean hasHandoffOfType(List<CasePost> board, ProblemType type) {
    return postsOfType(board, PostType.HANDOFF).stream()
        .anyMatch(h -> parseContent(h, HandoffContent.class).problemType() == type);
  }

  private boolean isWithdrawn(List<CasePost> board, Long proposalId) {
    return postsOfType(board, PostType.WITHDRAWAL).stream()
        .anyMatch(w -> parseContent(w, WithdrawalContent.class).proposalPostId().equals(proposalId));
  }

  private boolean hasVerdict(List<CasePost> board, Long proposalId) {
    return postsOfType(board, PostType.VERDICT).stream()
        .anyMatch(v -> parseContent(v, VerdictContent.class).proposalPostId().equals(proposalId));
  }

  int challengeRoundsForProposal(List<CasePost> board, Long proposalId) {
    return (int)
        postsOfType(board, PostType.CHALLENGE).stream()
            .filter(c -> parseContent(c, ChallengeContent.class).proposalPostId().equals(proposalId))
            .count();
  }

  private Actor ownerActor(ProblemType type) {
    return type.isPaymentProblem() ? Actor.BILLING : Actor.RESOLUTION;
  }

  private Actor actorFor(PostAuthor author) {
    return author == PostAuthor.BILLING ? Actor.BILLING : Actor.RESOLUTION;
  }

  private CasePost findById(List<CasePost> board, Long id) {
    return board.stream().filter(p -> p.id().equals(id)).findFirst().orElse(null);
  }

  private List<CasePost> postsOfType(List<CasePost> board, PostType type) {
    return board.stream().filter(p -> p.type() == type).toList();
  }

  private int countAgentTurns(List<CasePost> board) {
    return (int)
        board.stream()
            .filter(p -> p.author() != PostAuthor.SYSTEM && p.author() != PostAuthor.HUMAN)
            .count();
  }

  private <T> T parseContent(CasePost post, Class<T> type) {
    try {
      return MAPPER.readValue(post.contentJson(), type);
    } catch (JacksonException e) {
      throw new IllegalStateException(
          "Failed to parse post " + post.id() + " content as " + type.getSimpleName(), e);
    }
  }

  private record Candidate(Actor actor, CasePost post, String reason) {}
}
