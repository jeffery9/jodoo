import Std

-- Pure formal model of jodoo's planned autonomous agent-user runtime (R46–R49).
-- Scope: safety propositions over a single state snapshot and explicit transitions.
-- Out of scope: interleaving, liveness, crash recovery, and production Java conformance.

abbrev Uid := Nat
abbrev Res := Nat
abbrev Gen := Nat
abbrev Epoch := Nat
abbrev Key := Nat
abbrev Acl := Uid → Res → Prop

inductive SState where
  | running | paused | awaitingHuman | done | error | timeout | maxIterations | rejected
  deriving DecidableEq, Repr

inductive ToolKind where
  | pureRead | pureCompute | businessWrite | serverAction | contributed
  deriving DecidableEq, Repr

structure Budget where
  iterations : Nat
  toolCalls : Nat
  contextChars : Nat
  providerCalls : Nat
  deriving DecidableEq, Repr

structure Limits where
  iterations : Nat
  toolCalls : Nat
  contextChars : Nat
  providerCalls : Nat
  maxDepth : Nat
  deriving DecidableEq, Repr

structure Session where
  state : SState
  uid : Uid
  onBehalfOf : Option Uid
  generation : Gen
  currentGeneration : Gen
  leaseEpoch : Epoch
  driverEpoch : Epoch
  used : Budget
  limits : Limits
  triggerDepth : Nat
  skipAgentTrigger : Bool
  transcriptPreserved : Bool
  completionAsserted : Bool
  modelSaysDone : Bool
  pendingTool : Option ToolKind
  sandbox : Bool
  deriving DecidableEq, Repr

def withinBudget (u : Budget) (l : Limits) : Prop :=
  u.iterations ≤ l.iterations ∧ u.toolCalls ≤ l.toolCalls ∧
  u.contextChars ≤ l.contextChars ∧ u.providerCalls ≤ l.providerCalls

def monotonicBudget (u u' : Budget) : Prop :=
  u.iterations ≤ u'.iterations ∧ u.toolCalls ≤ u'.toolCalls ∧
  u.contextChars ≤ u'.contextChars ∧ u.providerCalls ≤ u'.providerCalls

def StepBudget (s s' : Session) : Prop :=
  monotonicBudget s.used s'.used ∧
  s'.used.iterations ≤ s.used.iterations + 1 ∧
  s'.used.toolCalls ≤ s.used.toolCalls + 1 ∧
  s'.used.providerCalls ≤ s.used.providerCalls + 1 ∧
  s'.used.contextChars = s.used.contextChars ∧
  s'.limits = s.limits

def EffectiveAcl (acl : Acl) (s : Session) (r : Res) : Prop :=
  acl s.uid r ∧ (∀ d, s.onBehalfOf = some d → acl d r)

def CanAdvanceBusiness (s : Session) : Prop :=
  s.state = SState.running ∧
  s.generation = s.currentGeneration ∧
  s.leaseEpoch = s.driverEpoch ∧
  withinBudget s.used s.limits ∧
  s.triggerDepth ≤ s.limits.maxDepth

def GenerationGated (s : Session) : Prop :=
  s.generation ≠ s.currentGeneration →
  s.state = SState.paused ∨ s.state = SState.awaitingHuman

def TriggerStep (s s' : Session) : Prop :=
  s'.triggerDepth = (if s.skipAgentTrigger then s.triggerDepth else s.triggerDepth + 1)

def FailureContract (s : Session) : Prop :=
  s.state ≠ SState.running → s.transcriptPreserved = true

def CompletionContract (s : Session) : Prop :=
  s.state = SState.done ↔ s.completionAsserted = true

def SandboxAllowed (t : ToolKind) : Prop :=
  match t with
  | ToolKind.pureRead | ToolKind.pureCompute => True
  | _ => False

def SandboxContract (s : Session) : Prop :=
  s.sandbox = true → ∀ t, s.pendingTool = some t → SandboxAllowed t

def TerminalFailureState (s : Session) : Prop :=
  s.state = SState.error ∨ s.state = SState.timeout ∨
  s.state = SState.maxIterations ∨ s.state = SState.rejected ∨
  s.state = SState.paused ∨ s.state = SState.awaitingHuman

def FailTransition (_s s' : Session) : Prop :=
  TerminalFailureState s' ∧ s'.transcriptPreserved = true

def SandboxExec (s s' : Session) : Prop :=
  s.sandbox = true ∧ s'.sandbox = true ∧
  (∀ t, s.pendingTool = some t → SandboxAllowed t) ∧
  s'.state = s.state ∧ s'.transcriptPreserved = true

def NoDuplicate (ks : List Key) : Prop := ∀ k, ks.count k ≤ 1

def uniqueInsert (k : Key) (ks : List Key) : List Key :=
  if k ∈ ks then ks else k :: ks

-- ---------------------------------------------------------------------------
-- LEAN-AGENT-001 -> INV-AGENT-001: effective ACL is the intersection of the
-- agent principal's ACL and the delegating user's ACL (no union, no elevation).
-- ---------------------------------------------------------------------------
theorem agent_acl_self (acl : Acl) (s : Session) (r : Res) :
    EffectiveAcl acl s r → acl s.uid r := by
  intro h
  exact h.1

theorem agent_acl_delegation (acl : Acl) (s : Session) (r : Res) (d : Uid) :
    s.onBehalfOf = some d → EffectiveAcl acl s r → acl d r := by
  intro hdel h
  exact h.2 d hdel

#print axioms agent_acl_self
#print axioms agent_acl_delegation

-- ---------------------------------------------------------------------------
-- LEAN-AGENT-002 -> INV-AGENT-002: a stale driver cannot advance the session,
-- and one session has at most one lease epoch at a time.
-- ---------------------------------------------------------------------------
theorem stale_driver_cannot_advance (s : Session) :
    s.driverEpoch < s.leaseEpoch → ¬ CanAdvanceBusiness s := by
  intro hstale hcan
  have heq : s.leaseEpoch = s.driverEpoch := hcan.2.2.1
  have hlt := hstale
  rw [heq] at hlt
  exact Nat.lt_irrefl s.driverEpoch hlt

theorem lease_epoch_unique (s : Session) (e1 e2 : Epoch) :
    s.leaseEpoch = e1 → s.leaseEpoch = e2 → e1 = e2 := by
  intro h1 h2
  exact h1.symm.trans h2

#print axioms stale_driver_cannot_advance
#print axioms lease_epoch_unique

-- ---------------------------------------------------------------------------
-- LEAN-AGENT-003 -> INV-AGENT-003: budgets are monotone and bounded; an
-- over-budget session cannot advance, and iteration count is bounded by limit.
-- ---------------------------------------------------------------------------
theorem over_budget_cannot_advance (s : Session) :
    ¬ withinBudget s.used s.limits → ¬ CanAdvanceBusiness s := by
  intro hover hcan
  exact hover hcan.2.2.2.1

theorem budget_bounds_iterations (s : Session) (k : Nat) :
    s.used.iterations = k → CanAdvanceBusiness s → k ≤ s.limits.iterations := by
  intro hk hcan
  rw [← hk]
  exact hcan.2.2.2.1.1

theorem budget_monotone_step (s s' : Session) :
    monotonicBudget s.used s'.used → s'.limits = s.limits →
    withinBudget s'.used s.limits → withinBudget s'.used s'.limits := by
  intro _ hlim hwithin
  simpa [hlim] using hwithin

theorem budget_step_preserves_limit (s s' : Session)
    (hstep : StepBudget s s') (hwithin : withinBudget s.used s.limits)
    (hiter : s.used.iterations < s.limits.iterations)
    (htool : s.used.toolCalls < s.limits.toolCalls)
    (hprov : s.used.providerCalls < s.limits.providerCalls) :
    withinBudget s'.used s'.limits := by
  rcases hstep with ⟨_, hiterStep, htoolStep, hprovStep, hcEq, hlim⟩
  rcases hwithin with ⟨_, _, hcL, _⟩
  unfold withinBudget
  rw [hlim, hcEq]
  exact ⟨Nat.le_trans hiterStep (Nat.succ_le_of_lt hiter),
         Nat.le_trans htoolStep (Nat.succ_le_of_lt htool),
         hcL,
         Nat.le_trans hprovStep (Nat.succ_le_of_lt hprov)⟩

#print axioms over_budget_cannot_advance
#print axioms budget_bounds_iterations
#print axioms budget_monotone_step
#print axioms budget_step_preserves_limit

-- ---------------------------------------------------------------------------
-- LEAN-AGENT-004 -> INV-AGENT-004: generation mismatch blocks business
-- advancement; with the R46 generation gate the session is paused/awaitingHuman.
-- ---------------------------------------------------------------------------
theorem generation_mismatch_cannot_advance (s : Session) :
    s.generation ≠ s.currentGeneration → ¬ CanAdvanceBusiness s := by
  intro hne hcan
  exact hne hcan.2.1

theorem generation_gate (s : Session) (hg : GenerationGated s)
    (hne : s.generation ≠ s.currentGeneration) :
    ¬ CanAdvanceBusiness s ∧ (s.state = SState.paused ∨ s.state = SState.awaitingHuman) := by
  exact ⟨generation_mismatch_cannot_advance s hne, hg hne⟩

#print axioms generation_mismatch_cannot_advance
#print axioms generation_gate

-- ---------------------------------------------------------------------------
-- LEAN-AGENT-005 -> INV-AGENT-005: deduplicated event keys allow at most one
-- job / business effect per key.
-- ---------------------------------------------------------------------------
theorem uniqueInsert_preserves (ks : List Key) (k : Key) :
    NoDuplicate ks → NoDuplicate (uniqueInsert k ks) := by
  intro h x
  unfold uniqueInsert
  by_cases hk : k ∈ ks
  · simpa [hk] using h x
  · by_cases hx : x = k
    · subst hx
      have hc : List.count x ks = 0 := List.count_eq_zero_of_not_mem hk
      simp [hk, hc]
    · have hkn : k ≠ x := fun hEq => hx hEq.symm
      simpa [hk, hkn] using h x

theorem dedup_at_most_one_job (ks : List Key) (k : Key) :
    NoDuplicate ks → (uniqueInsert k ks).count k ≤ 1 := by
  intro h
  exact uniqueInsert_preserves ks k h k

theorem uniqueInsert_idempotent (ks : List Key) (k : Key) :
    uniqueInsert k (uniqueInsert k ks) = uniqueInsert k ks := by
  unfold uniqueInsert
  by_cases hk : k ∈ ks <;> simp [hk]

#print axioms uniqueInsert_preserves
#print axioms dedup_at_most_one_job
#print axioms uniqueInsert_idempotent

-- ---------------------------------------------------------------------------
-- LEAN-AGENT-006 -> INV-AGENT-006: skip_agent_trigger keeps trigger depth
-- stable, and any trigger chain is bounded by the configured max depth.
-- ---------------------------------------------------------------------------
theorem self_trigger_depth_stable (s s' : Session) :
    s.skipAgentTrigger = true → TriggerStep s s' → s'.triggerDepth = s.triggerDepth := by
  intro hskip hstep
  unfold TriggerStep at hstep
  simp [hskip] at hstep
  exact hstep

theorem trigger_depth_exceeded_cannot_advance (s : Session) :
    s.limits.maxDepth < s.triggerDepth → ¬ CanAdvanceBusiness s := by
  intro hdeep hcan
  exact Nat.not_lt_of_ge hcan.2.2.2.2 hdeep

theorem trigger_chain_bounded (s : Session) (n : Nat) :
    s.triggerDepth + n ≤ s.limits.maxDepth → n ≤ s.limits.maxDepth := by
  intro h
  have hn : n ≤ s.triggerDepth + n := Nat.le_add_left n s.triggerDepth
  exact Nat.le_trans hn h

theorem trigger_step_blocks_at_max_depth (s s' : Session)
    (hskip : s.skipAgentTrigger = false)
    (hmax : s.triggerDepth = s.limits.maxDepth)
    (hlim : s'.limits = s.limits)
    (hstep : TriggerStep s s') : ¬ CanAdvanceBusiness s' := by
  intro hcan
  unfold TriggerStep at hstep
  simp [hskip] at hstep
  have hgt : s'.limits.maxDepth < s'.triggerDepth := by
    rw [hlim, hstep, hmax]
    exact Nat.lt_succ_self s.limits.maxDepth
  exact Nat.not_lt_of_ge hcan.2.2.2.2 hgt

#print axioms self_trigger_depth_stable
#print axioms trigger_depth_exceeded_cannot_advance
#print axioms trigger_step_blocks_at_max_depth
#print axioms trigger_chain_bounded

-- ---------------------------------------------------------------------------
-- LEAN-AGENT-007 -> INV-AGENT-007: no dangling running state after failure,
-- and the durable transcript survives a business rollback.
-- ---------------------------------------------------------------------------
theorem failure_not_running (s : Session) :
    s.state = SState.error → s.state ≠ SState.running := by
  intro herr hrun
  rw [hrun] at herr
  cases herr

theorem failure_preserves_transcript (s : Session) (h : FailureContract s)
    (hst : s.state ≠ SState.running) : s.transcriptPreserved = true := by
  exact h hst

theorem failure_transition_never_running (s s' : Session) (h : FailTransition s s') :
    s'.state ≠ SState.running ∧ s'.transcriptPreserved = true := by
  rcases h with ⟨hterm, htr⟩
  constructor
  · intro hrun
    simp [TerminalFailureState, hrun] at hterm
  · exact htr

#print axioms failure_not_running
#print axioms failure_preserves_transcript
#print axioms failure_transition_never_running

-- ---------------------------------------------------------------------------
-- LEAN-AGENT-008 -> INV-AGENT-008: model text alone never establishes done;
-- completion requires the rule-derived assertion.
-- ---------------------------------------------------------------------------
theorem model_text_not_completion (s : Session) (h : CompletionContract s) :
    s.modelSaysDone = true → s.completionAsserted ≠ true → s.state ≠ SState.done := by
  intro hm hna hdone
  exact hna (h.mp hdone)

#print axioms model_text_not_completion

-- ---------------------------------------------------------------------------
-- LEAN-AGENT-009 -> INV-AGENT-009: sandbox accepts only pure tools and leaves
-- no persistent business state change.
-- ---------------------------------------------------------------------------
def RollbackOnly (s s' : Session) : Prop :=
  s'.state = s.state ∧ s'.transcriptPreserved = true

theorem sandbox_rejects_server_action (s : Session) (h : SandboxContract s)
    (hsb : s.sandbox = true) : s.pendingTool ≠ some ToolKind.serverAction := by
  intro hp
  exact h hsb ToolKind.serverAction hp

theorem sandbox_rejects_contributed_tool (s : Session) (h : SandboxContract s)
    (hsb : s.sandbox = true) : s.pendingTool ≠ some ToolKind.contributed := by
  intro hp
  exact h hsb ToolKind.contributed hp

theorem sandbox_no_persistent_change (s s' : Session) (hrb : RollbackOnly s s') :
    s'.state = s.state ∧ s'.transcriptPreserved = true := by
  exact hrb

theorem sandbox_never_business_write (s s' : Session) (h : SandboxExec s s') :
    s.pendingTool ≠ some ToolKind.businessWrite ∧
    s'.state = s.state ∧ s'.transcriptPreserved = true := by
  rcases h with ⟨_, _, hall, hst, htr⟩
  exact ⟨fun hp => hall ToolKind.businessWrite hp, hst, htr⟩

#print axioms sandbox_rejects_server_action
#print axioms sandbox_rejects_contributed_tool
#print axioms sandbox_no_persistent_change
#print axioms sandbox_never_business_write
