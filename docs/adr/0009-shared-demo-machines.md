# ADR 0009: Demos are named accounts on shared machines, one machine per distribution

Status: accepted and built (2026-12-20). Supersedes [ADR 0007](0007-demo-sandboxes.md).

## Context

ADR 0007 gave every demo user a throwaway rootless Podman container behind a forced-command wrapper, with a public "try a demo" form that
anyone could use with an email address. In practice demos are for people someone has chosen to invite, and they want their files to stay
for as long as the demo lasts. Containers that vanish when idle, a queue for a limited number of them, a public request form with mail
limits and an expiry clock were all machinery for a case that is not used. The shared demo machine (named Linux accounts on one VM,
reached through the `cochall-accounts` forced command) already did what the invited demos needed, but offered one distribution only.

## Decision

- Every demo is a named account on the shared demo machines. The per-user containers, the queue, the wrapper, the idle reaper and the
  container images are removed, and so is the public sign-up (the "Try a demo" link, `/demo`, the emailed links and their limits).
- There is one machine per distribution. A person has the same username and uid on every machine, and chooses a distribution by
  choosing a machine. An account is made on every machine when the demo starts, so a person can try each, and is removed from every
  machine when the demo ends. Cochall remembers the name and uid once, so a rebuilt machine gets everyone back with their files.
- A demo link is made by an administrator for one named person, and the username is required. Nothing creates a demo account without one.
- Cochall holds no root credential on any machine: for each it has one SSH key that may run only `cochall-accounts`, which validates every
  argument and only touches accounts it made itself.
- Machines are rows in the database (`demo_machine`), managed on `/admin/demo`: add (Cochall fetches the host key and the administrator
  confirms its fingerprint), re-pin by adding again with the same key, remove. A setting would have meant a secret or variable to edit and
  a restart for every machine added. `COCHALL_DEMO_MACHINES`, or the older single-machine settings, only fill an empty table, once, so a
  deployment that already named its machines keeps them.

## Consequences

- People share a kernel with each other on a machine, which containers did not. The accounts are unprivileged, homes are mode 0700 on a
  `nosuid,nodev` disk, `/proc` hides other people's processes, and limits and quotas apply; the machines can reach nothing, hold nothing
  but demo files, and can be rebuilt at any time. This is acceptable because the people are invited.
- Each distribution is a VM to run. `demo-vm/vm.sh` builds apt-based images (Debian, Ubuntu) and, with `COCHALL_VM_FAMILY=rhel`, the Red
  Hat family (Rocky Linux), from one first-boot file whose lines are marked for their family.
- Anything a person leaves running or fills up is theirs alone to the extent the limits allow, so the limits matter more than they did.
- Existing `demo_sandbox` rows are dropped by migration `V18`. Hosts named `shared-<name>` from the single-machine version are replaced by
  `shared-<name>-<machine>` the first time each person opens a machine.
