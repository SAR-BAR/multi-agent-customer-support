package com.sarbar.support.domain.port.out;

import com.sarbar.support.domain.record.TriageFinding;

public interface TriageAgent {

  TriageFinding analyze(Long conversationId, String currentMessage);
}
