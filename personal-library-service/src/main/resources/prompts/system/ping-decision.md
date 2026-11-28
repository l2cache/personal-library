---
id: system/ping-decision
version: 1
role: classification
vendor: typesafe
model: jev-1.14.0
variables: [message]
questions:
  billing:
    type: yes-no
    criteria:
      yes: The message is about a payment, an invoice or a refund.
      no: The message is about something else.
    # Confidence is calibrated per vendor and per model version: 0.7 from one vendor is not 0.7 from another.
    # accept-at-by-vendor is where each vendor's calibration is recorded; reject-at marks a confident "no".
    accept-at: 0.7
    accept-at-by-vendor: { openai: 0.75 }
    reject-at: 0.3
    reject-at-by-vendor: { openai: 0.25 }
  tone:
    type: choice
    options:
      angry: An upset or hostile message
      calm: A neutral or polite message
      excited: An enthusiastic or eager message
    accept-at: 0.5
    accept-at-by-vendor: { openai: 0.45 }
  urgency:
    type: score
    levels:
      - { label: can-wait, description: Nothing needs to happen soon }
      - { label: this-week, description: Needs attention this week }
      - { label: today, description: Needs attention today }
    min-level: 1
    accept-at: 0.5
    accept-at-by-vendor: { openai: 0.55 }
---
## State
{{message}}

## Question billing
Is this message about billing?

## Question tone
What is the tone of this message?

## Question urgency
How urgent is this message?
