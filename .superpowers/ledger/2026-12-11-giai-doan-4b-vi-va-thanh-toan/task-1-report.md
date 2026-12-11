# Task 1 report: wallet-provider
TDD: wrote TestcontainersConfiguration + WalletApiTests first; `./mvnw -B -pl wallet-provider test` failed
("Unable to find a @SpringBootConfiguration", no main classes). Then implemented application, Wallets (JdbcClient,
4-step debit order from the brief), WalletController (Bean Validation), ApiKeyFilter, DebitConflictException
(ResponseStatusException 409), migration, application.yml, pom (+ root module line).
Result: Tests run: 17, Failures: 0, Errors: 0 - BUILD SUCCESS (12 test methods; the parameterized bad-amount test runs 5x).
Dockerfile/CI untouched (Dockerfile is Task 3; CI has no per-module list needing change).
Extra: the 65-char merchantTxnId case is a separate test (debit_tooLongMerchantTxnId_is400).
