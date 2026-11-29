# Applying the book to your web shop's test suite

The passages say nothing about 900 tests specifically, about how to cut a three-hour run, or about how to find the cause of random failures. What they offer is a set of principles. Where I go beyond them, I mark it as my own reading.

## 1. Rebalance the pyramid toward unit tests

- The book describes unit tests as the lowest-level tests, written by the engineer developing the feature. [P8]
- They should ideally run on every commit, and they stub external and database calls, which makes them fast. [P8]
- They are the quickest and cheapest tests to write and have the biggest ROI of all test types. [P8]
- The unit layer is described as the bulkiest layer of the pyramid. [P8]
- Applied to your case, this would mean that your four developers start writing unit tests for new and changed code. Your suite is almost all UI tests, so it is the reverse of the pyramid the book describes.
- Unit tests alone miss errors that come from several modules communicating. [P8] The book names integration/API tests for that gap, but the passages here do not describe them further. [P8]

## 2. Be selective about what stays as a UI test

- The book says to focus on the core business logic and the scenarios around it. [P2]
- It warns against automating tests just because they are easy to automate. [P6]
- Applied to your case, this would mean reviewing the 900 tests. You would keep the end-to-end tests that protect core shop flows and note which tests are not worth keeping. This is my reading; the book does not give a method for pruning.

## 3. Treat the random failures as a quality problem

- Automated tests that gate deployment should avoid false positives and false negatives. [P7]
- Unit-level strategy should include a way to quarantine flaky unit tests. [P8]
- Applied to your case, this would mean applying the same quarantine idea to the flaky UI tests. That extension is mine, because the book states it for unit tests.

## Where the books do not help

- They give no numbers for a target mix of unit, API and UI tests.
- They do not explain how to diagnose a specific flaky test.
