package com.sarbar.support.adapter.out.agent.llm;

import com.sarbar.support.domain.port.out.TriageAgent;
import com.sarbar.support.domain.record.TriageFinding;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component
@Profile("local")
public class TriageAgentLlm implements TriageAgent {

  private static final Logger log = LoggerFactory.getLogger(TriageAgentLlm.class);

  private final TriageAssistant assistant;

  public TriageAgentLlm(TriageAssistant assistant) {
    this.assistant = assistant;
  }

  @Override
  public TriageFinding analyze(Long conversationId, String currentMessage) {
    try {
      TriageFinding finding = assistant.analyze(conversationId, currentMessage);
      log.info(
          "Triage finding: problems={}, generalType={}",
          finding.problems().size(),
          finding.generalType());
      return validate(finding);
    } catch (Exception e) {
      log.warn("Triage failed, retrying once: {}", e.getMessage());
      try {
        TriageFinding finding = assistant.analyze(conversationId, currentMessage);
        return validate(finding);
      } catch (Exception retryEx) {
        log.error("Triage retry failed, escalating: {}", retryEx.getMessage());
        throw new AgentFailureException("Triage agent failed after retry", retryEx);
      }
    }
  }

  private TriageFinding validate(TriageFinding finding) {
    if (finding.problems() == null
        || finding.orderIds() == null
        || finding.missingFields() == null) {
      throw new IllegalStateException("Triage finding has null required fields");
    }
    return finding;
  }
}
