.PHONY: demo stage-java apk test relay-test

# Judge path placeholder. A later phase starts `relate serve --mcp` against
# data/demo.rl and opens a static viewer. This target is intentionally a
# no-op message so `make demo` has a home in the README today.
demo:
	@echo "Pocket Memory: make demo is a placeholder."
	@echo "Planned: relate serve --mcp on data/demo.rl, plus a static web viewer."
	@echo "Not built in this scaffold. See README.md."

# Copy and patch the Relate Java client without compiling librelate_ffi.so.
stage-java:
	SKIP_NATIVE=1 bash scripts/build-relate-android.sh

test:
	cd android && ./gradlew :mcp:test

relay-test:
	cd relay && npm test && npm run typecheck

apk:
	bash scripts/build-relate-android.sh
	cd android && ./gradlew assembleDebug
