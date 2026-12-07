# PcRoot: notes for agents

- No Android build here (`m`, `lunch`, soong, ninja): never, and never on the build machine. Check the app with
  `tools/typecheck.sh` (`PCROOT_JARS=<dir with framework.jar and kotlinx_coroutines.jar>`), the daemon with
  `make -C daemon test-build` and a run on the host (README, "Try without a device"). JVMs at -Xmx1.5g or less.
- The owner asked for no tests in this project (overrides the global TDD rule). Keep the pure logic in `core/`.
- Names start with an English verb or prefix (`is`, `has`, `on`, `find`, `build`, `apply`). Tables over if/else.
- Root is off by default and must stay so: the daemon treats a missing or unreadable `enabled` file as off. Do
  not add a path that lets a caller other than root reach the manager's socket or write the policy.
- The wire format is in `daemon/src/proto.h`; the policy and log formats are in `core/` and in the daemon
  (`findPolicy`, `writeLog`): change both sides together.
- UI text: pt-BR in `res/values-pt`, English in `res/values`; what happened and what to do, no em dash.
- Not run on a device yet (no build was allowed): the daemon and `su` were run on the host only; the manager,
  the provider and the prompt are checked with the typecheck and by reading the framework.
- Commits: small, one topic, English, no AI attribution lines.
- Root off must leave no `su` on the device: the client lives at `/system_ext/bin/pcroot/pcroot-client` and
  pc-rootd mounts it as `/vendor/xbin/su` only while `enabled` is 1. Never install a file named `su` or put the
  client on a PATH directory.
