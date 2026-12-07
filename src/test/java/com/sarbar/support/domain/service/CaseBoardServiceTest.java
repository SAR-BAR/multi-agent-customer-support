package com.sarbar.support.domain.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sarbar.support.domain.model.CasePost;
import com.sarbar.support.domain.model.OrderStatus;
import com.sarbar.support.domain.model.PaymentStatus;
import com.sarbar.support.domain.model.PostAuthor;
import com.sarbar.support.domain.model.PostType;
import com.sarbar.support.domain.model.ProblemType;
import com.sarbar.support.domain.port.out.CasePostRepository;
import com.sarbar.support.domain.record.Facts;
import com.sarbar.support.domain.record.post.ChallengeContent;
import com.sarbar.support.domain.record.post.EvidenceReplyContent;
import com.sarbar.support.domain.record.post.FactsContent;
import com.sarbar.support.domain.record.post.ProposalContent;
import com.sarbar.support.domain.record.post.WithdrawalContent;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

class CaseBoardServiceTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private InMemoryCasePostRepository repository;
  private CaseBoardService service;

  @BeforeEach
  void setUp() {
    repository = new InMemoryCasePostRepository();
    service = new CaseBoardService(repository);
  }

  @Test
  void addPost_withNoEvidence_succeeds() {
    CasePost post = makePost(1L, PostAuthor.SYSTEM, PostType.FACTS, null, null);
    CasePost saved = service.addPost(post);
    assertThat(saved.id()).isNotNull();
  }

  @Test
  void addPost_withValidEvidence_succeeds() {
    CasePost facts = service.addPost(makePost(1L, PostAuthor.SYSTEM, PostType.FACTS, null, null));

    CasePost proposal =
        makePost(
            1L, PostAuthor.RESOLUTION, PostType.PROPOSAL, List.of(facts.id().toString()), null);
    CasePost saved = service.addPost(proposal);
    assertThat(saved.id()).isNotNull();
  }

  @Test
  void addPost_withNonExistentEvidence_throws() {
    CasePost post = makePost(1L, PostAuthor.RESOLUTION, PostType.PROPOSAL, List.of("999"), null);
    assertThatThrownBy(() -> service.addPost(post))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("Evidence post not found: 999");
  }

  @Test
  void addPost_withEvidenceFromDifferentCase_throws() {
    CasePost otherCaseFacts =
        service.addPost(makePost(2L, PostAuthor.SYSTEM, PostType.FACTS, null, null));

    CasePost post =
        makePost(
            1L,
            PostAuthor.RESOLUTION,
            PostType.PROPOSAL,
            List.of(otherCaseFacts.id().toString()),
            null);
    assertThatThrownBy(() -> service.addPost(post))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("belongs to a different case");
  }

  @Test
  void addPost_citingUncitableType_throws() {
    CasePost mood = service.addPost(makePost(1L, PostAuthor.TRIAGE, PostType.MOOD, null, null));

    CasePost post =
        makePost(1L, PostAuthor.RESOLUTION, PostType.PROPOSAL, List.of(mood.id().toString()), null);
    assertThatThrownBy(() -> service.addPost(post))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("cannot be cited as evidence");
  }

  @Test
  void addPost_withValidReplyTo_succeeds() {
    CasePost challenge =
        service.addPost(makePost(1L, PostAuthor.RISK, PostType.CHALLENGE, null, null));

    CasePost reply =
        makePost(1L, PostAuthor.RESOLUTION, PostType.EVIDENCE_REPLY, null, challenge.id());
    CasePost saved = service.addPost(reply);
    assertThat(saved.id()).isNotNull();
  }

  @Test
  void addPost_withReplyToFromDifferentCase_throws() {
    CasePost otherPost =
        service.addPost(makePost(2L, PostAuthor.RISK, PostType.CHALLENGE, null, null));

    CasePost reply =
        makePost(1L, PostAuthor.RESOLUTION, PostType.EVIDENCE_REPLY, null, otherPost.id());
    assertThatThrownBy(() -> service.addPost(reply))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("belongs to a different case");
  }

  @Test
  void addPost_withInvalidEvidenceId_throws() {
    CasePost post =
        makePost(1L, PostAuthor.RESOLUTION, PostType.PROPOSAL, List.of("not-a-number"), null);
    assertThatThrownBy(() -> service.addPost(post))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("not a valid post ID");
  }

  @Test
  void allPosts_returnsPostsInOrder() {
    service.addPost(makePost(1L, PostAuthor.SYSTEM, PostType.PROBLEM, null, null));
    service.addPost(makePost(1L, PostAuthor.SYSTEM, PostType.FACTS, null, null));
    service.addPost(makePost(1L, PostAuthor.RESOLUTION, PostType.PROPOSAL, null, null));

    List<CasePost> posts = service.allPosts(1L);
    assertThat(posts).hasSize(3);
    assertThat(posts.get(0).type()).isEqualTo(PostType.PROBLEM);
    assertThat(posts.get(1).type()).isEqualTo(PostType.FACTS);
    assertThat(posts.get(2).type()).isEqualTo(PostType.PROPOSAL);
  }

  @Test
  void addPost_moneyProposalWithAmountInFacts_succeeds() {
    service.addPost(factsPost(1L));

    CasePost proposal = proposalPost(1L, PostAuthor.RESOLUTION, 5000);
    CasePost saved = service.addPost(proposal);
    assertThat(saved.id()).isNotNull();
  }

  @Test
  void addPost_moneyProposalWithAmountNotInFacts_throws() {
    service.addPost(factsPost(1L));

    CasePost proposal = proposalPost(1L, PostAuthor.RESOLUTION, 99999);
    assertThatThrownBy(() -> service.addPost(proposal))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("is not a figure present in FACTS");
  }

  @Test
  void addPost_moneyProposalWithNoFacts_throws() {
    CasePost proposal = proposalPost(1L, PostAuthor.RESOLUTION, 5000);
    assertThatThrownBy(() -> service.addPost(proposal))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("no FACTS");
  }

  @Test
  void addPost_withdrawalOfOwnProposal_succeeds() {
    service.addPost(factsPost(1L));
    CasePost proposal = service.addPost(proposalPost(1L, PostAuthor.RESOLUTION, 5000));

    CasePost withdrawal = withdrawalPost(1L, PostAuthor.RESOLUTION, proposal.id());
    CasePost saved = service.addPost(withdrawal);
    assertThat(saved.id()).isNotNull();
  }

  @Test
  void addPost_withdrawalOfAnotherAuthorsProposal_throws() {
    service.addPost(factsPost(1L));
    CasePost proposal = service.addPost(proposalPost(1L, PostAuthor.RESOLUTION, 5000));

    CasePost withdrawal = withdrawalPost(1L, PostAuthor.BILLING, proposal.id());
    assertThatThrownBy(() -> service.addPost(withdrawal))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("own proposal");
  }

  @Test
  void addPost_evidenceReplyToChallengeOnOwnProposal_succeeds() {
    service.addPost(factsPost(1L));
    CasePost proposal = service.addPost(proposalPost(1L, PostAuthor.RESOLUTION, 5000));
    CasePost challenge = service.addPost(challengePost(1L, proposal.id()));

    CasePost reply = evidenceReplyPost(1L, PostAuthor.RESOLUTION, challenge.id());
    CasePost saved = service.addPost(reply);
    assertThat(saved.id()).isNotNull();
  }

  @Test
  void addPost_evidenceReplyToChallengeOnAnotherAuthorsProposal_throws() {
    service.addPost(factsPost(1L));
    CasePost proposal = service.addPost(proposalPost(1L, PostAuthor.RESOLUTION, 5000));
    CasePost challenge = service.addPost(challengePost(1L, proposal.id()));

    CasePost reply = evidenceReplyPost(1L, PostAuthor.BILLING, challenge.id());
    assertThatThrownBy(() -> service.addPost(reply))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("own proposal");
  }

  private static CasePost factsPost(Long caseId) {
    Facts facts =
        new Facts(
            "ORD-001",
            new Facts.OrderSummary("ORD-001", OrderStatus.SHIPPED, 250000, 5000, Instant.now()),
            List.of(new Facts.PaymentSummary(1L, PaymentStatus.COMPLETED, 250000, "UPI", null)),
            List.of(),
            250000,
            null,
            null,
            100000,
            List.of());
    return makePost(
        caseId, PostAuthor.SYSTEM, PostType.FACTS, toJson(new FactsContent(facts)), null, null);
  }

  private static CasePost proposalPost(Long caseId, PostAuthor author, int amountPaise) {
    ProposalContent content =
        new ProposalContent(ProblemType.LATE_DELIVERY, "refund", amountPaise, List.of(), "test");
    return makePost(caseId, author, PostType.PROPOSAL, toJson(content), null, null);
  }

  private static CasePost withdrawalPost(Long caseId, PostAuthor author, Long proposalPostId) {
    return makePost(
        caseId,
        author,
        PostType.WITHDRAWAL,
        toJson(new WithdrawalContent(proposalPostId, "x")),
        null,
        null);
  }

  private static CasePost challengePost(Long caseId, Long proposalPostId) {
    return makePost(
        caseId,
        PostAuthor.RISK,
        PostType.CHALLENGE,
        toJson(new ChallengeContent(proposalPostId, "why?")),
        null,
        null);
  }

  private static CasePost evidenceReplyPost(Long caseId, PostAuthor author, Long challengePostId) {
    EvidenceReplyContent content = new EvidenceReplyContent(challengePostId, List.of(), "because");
    return makePost(
        caseId, author, PostType.EVIDENCE_REPLY, toJson(content), null, challengePostId);
  }

  private static String toJson(Object value) {
    return MAPPER.writeValueAsString(value);
  }

  private static CasePost makePost(
      Long caseId, PostAuthor author, PostType type, List<String> evidenceIds, Long replyTo) {
    return makePost(caseId, author, type, "{}", evidenceIds, replyTo);
  }

  private static CasePost makePost(
      Long caseId,
      PostAuthor author,
      PostType type,
      String contentJson,
      List<String> evidenceIds,
      Long replyTo) {
    return new CasePost(
        null, caseId, author, type, contentJson, evidenceIds, replyTo, Instant.now());
  }

  static class InMemoryCasePostRepository implements CasePostRepository {

    private final List<CasePost> posts = new ArrayList<>();
    private final AtomicLong idGenerator = new AtomicLong(1);

    @Override
    public List<CasePost> findByCaseId(Long caseId) {
      return posts.stream().filter(p -> p.caseId().equals(caseId)).toList();
    }

    @Override
    public List<CasePost> findByCaseIdAndType(Long caseId, PostType type) {
      return posts.stream().filter(p -> p.caseId().equals(caseId) && p.type() == type).toList();
    }

    @Override
    public Optional<CasePost> findById(Long id) {
      return posts.stream().filter(p -> p.id().equals(id)).findFirst();
    }

    @Override
    public CasePost append(CasePost post) {
      CasePost saved =
          new CasePost(
              idGenerator.getAndIncrement(),
              post.caseId(),
              post.author(),
              post.type(),
              post.contentJson(),
              post.evidenceIds(),
              post.replyTo(),
              post.createdAt());
      posts.add(saved);
      return saved;
    }
  }
}
