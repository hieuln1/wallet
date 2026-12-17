<!-- nexxo-fp: f81a66a1 -->
# Fix: CI browser-test job failed on a Maven Central rate limit

- Tool and model: Claude Code / Claude Sonnet 5.5
- Task: find why the e2e CI job failed after the push. The user pasted the failing step's log.
- Cause: the Docker build's `./gradlew bootJar` got "429 Too Many Requests" from repo.maven.apache.org on the CI runner. Not a code fault.
- Change: Dockerfile retries the Gradle build up to 3 times with 20 and 40 second pauses. This also helps Cloud Build, which can hit the same limit.
- Files changed: Dockerfile
- Checks: the image still builds locally and contains /app.jar; the retry shell logic succeeds on the third attempt. A real 429 cannot be reproduced here, so the fix is only proven by the next CI run.
