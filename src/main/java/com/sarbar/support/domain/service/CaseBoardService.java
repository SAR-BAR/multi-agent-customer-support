package com.sarbar.support.domain.service;

import com.sarbar.support.domain.model.CasePost;
import com.sarbar.support.domain.model.PostType;
import com.sarbar.support.domain.port.out.CasePostRepository;
import com.sarbar.support.domain.record.Facts;
import com.sarbar.support.domain.record.post.ChallengeContent;
import com.sarbar.support.domain.record.post.EvidenceReplyContent;
import com.sarbar.support.domain.record.post.FactsContent;
import com.sarbar.support.domain.record.post.WithdrawalContent;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

public class CaseBoardService {

  private static final Set<PostType> CITABLE_TYPES =
      Set.of(
          PostType.FACTS,
          PostType.PROPOSAL,
          PostType.CHALLENGE,
          PostType.EVIDENCE_REPLY,
          PostType.VERDICT);

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final CasePostRepository casePostRepository;

  public CaseBoardService(CasePostRepository casePostRepository) {
    this.casePostRepository = casePostRepository;
  }

  public CasePost addPost(CasePost post) {
    validateEvidenceIds(post);
    validateReplyTo(post);
    validateProposalAmount(post);
    validateWithdrawal(post);
    validateEvidenceReply(post);
    return casePostRepository.append(post);
  }

  public List<CasePost> allPosts(Long caseId) {
    return casePostRepository.findByCaseId(caseId);
  }

  private void validateEvidenceIds(CasePost post) {
    if (post.evidenceIds() == null || post.evidenceIds().isEmpty()) {
      return;
    }
    for (String evidenceIdStr : post.evidenceIds()) {
      Long evidenceId = parsePostId(evidenceIdStr, "evidenceId");
      CasePost cited =
          casePostRepository
              .findById(evidenceId)
              .orElseThrow(
                  () -> new IllegalArgumentException("Evidence post not found: " + evidenceId));
      if (!cited.caseId().equals(post.caseId())) {
        throw new IllegalArgumentException(
            "Evidence post " + evidenceId + " belongs to a different case");
      }
      if (!CITABLE_TYPES.contains(cited.type())) {
        throw new IllegalArgumentException(
            "Post type " + cited.type() + " cannot be cited as evidence");
      }
    }
  }

  private void validateReplyTo(CasePost post) {
    if (post.replyTo() == null) {
      return;
    }
    CasePost parent =
        casePostRepository
            .findById(post.replyTo())
            .orElseThrow(
                () -> new IllegalArgumentException("replyTo post not found: " + post.replyTo()));
    if (!parent.caseId().equals(post.caseId())) {
      throw new IllegalArgumentException(
          "replyTo post " + post.replyTo() + " belongs to a different case");
    }
  }

  private void validateProposalAmount(CasePost post) {
    if (post.type() != PostType.PROPOSAL) {
      return;
    }
    int amountPaise = readAmountPaise(post);
    if (amountPaise <= 0) {
      return;
    }
    Facts facts = latestFacts(post.caseId());
    if (facts == null) {
      throw new IllegalArgumentException(
          "Proposal amount cannot be validated: no FACTS on case " + post.caseId());
    }
    if (!factsFigures(facts).contains(amountPaise)) {
      throw new IllegalArgumentException(
          "Proposal amount " + amountPaise + " is not a figure present in FACTS");
    }
  }

  private void validateWithdrawal(CasePost post) {
    if (post.type() != PostType.WITHDRAWAL) {
      return;
    }
    Long proposalPostId = parse(post, WithdrawalContent.class).proposalPostId();
    if (proposalPostId == null) {
      throw new IllegalArgumentException("Withdrawal must cite a proposalPostId");
    }
    CasePost proposal = requireSameCasePost(proposalPostId, post.caseId(), "Withdrawn proposal");
    if (proposal.type() != PostType.PROPOSAL) {
      throw new IllegalArgumentException("Withdrawal must cite a PROPOSAL, not " + proposal.type());
    }
    if (proposal.author() != post.author()) {
      throw new IllegalArgumentException("Withdrawal can only take back the author's own proposal");
    }
  }

  private void validateEvidenceReply(CasePost post) {
    if (post.type() != PostType.EVIDENCE_REPLY) {
      return;
    }
    Long challengePostId = parse(post, EvidenceReplyContent.class).challengePostId();
    if (challengePostId == null) {
      return;
    }
    CasePost challenge = requireSameCasePost(challengePostId, post.caseId(), "Challenge");
    if (challenge.type() != PostType.CHALLENGE) {
      throw new IllegalArgumentException(
          "Evidence reply must cite a CHALLENGE, not " + challenge.type());
    }
    Long challengedProposalId = parse(challenge, ChallengeContent.class).proposalPostId();
    CasePost challenged =
        requireSameCasePost(challengedProposalId, post.caseId(), "Challenged proposal");
    if (challenged.author() != post.author()) {
      throw new IllegalArgumentException(
          "Evidence reply can only answer a challenge on the author's own proposal");
    }
  }

  private CasePost requireSameCasePost(Long postId, Long caseId, String label) {
    CasePost found =
        casePostRepository
            .findById(postId)
            .orElseThrow(() -> new IllegalArgumentException(label + " not found: " + postId));
    if (!found.caseId().equals(caseId)) {
      throw new IllegalArgumentException(label + " " + postId + " belongs to a different case");
    }
    return found;
  }

  private Facts latestFacts(Long caseId) {
    List<CasePost> factsPosts = casePostRepository.findByCaseIdAndType(caseId, PostType.FACTS);
    if (factsPosts.isEmpty()) {
      return null;
    }
    return parse(factsPosts.getLast(), FactsContent.class).facts();
  }

  private static Set<Integer> factsFigures(Facts facts) {
    Set<Integer> figures = new HashSet<>();
    figures.add(facts.order().totalPaise());
    figures.add(facts.order().deliveryFeePaise());
    figures.add(facts.invoiceTotalPaise());
    figures.add(facts.refundableAmountPaise());
    for (Facts.PaymentSummary payment : facts.payments()) {
      figures.add(payment.amountPaise());
    }
    for (Facts.InvoiceLineSummary line : facts.invoiceLines()) {
      figures.add(line.lineTotalPaise());
    }
    return figures;
  }

  private int readAmountPaise(CasePost post) {
    try {
      return MAPPER.readTree(post.contentJson()).path("amountPaise").asInt();
    } catch (JacksonException e) {
      throw new IllegalStateException("Failed to parse post " + post.id() + " amount", e);
    }
  }

  private <T> T parse(CasePost post, Class<T> type) {
    try {
      return MAPPER.readValue(post.contentJson(), type);
    } catch (JacksonException e) {
      throw new IllegalStateException(
          "Failed to parse post " + post.id() + " as " + type.getSimpleName(), e);
    }
  }

  private static Long parsePostId(String value, String fieldName) {
    try {
      return Long.parseLong(value);
    } catch (NumberFormatException e) {
      throw new IllegalArgumentException(fieldName + " is not a valid post ID: " + value);
    }
  }
}
