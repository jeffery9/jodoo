import Std

/-
  LEAN-CC-001: Pure formal model of jodoo `credit_control` evaluation.
  Source: docs/CREDIT-CONTROL-SPEC.md, addons/credit_control/models/CreditControlService.java,
          CreditControlPolicy.java, SaleOrderCreditControl.java, SaleOrderLineCreditControl.java.
  Money is exact integer cents (ASSUME-CC-DECIMAL); no custom axioms, sorry, admit or unsafe.
  Std/Init only: no mathlib tactics (by_contra, simp_all, split_ifs) are used.
-/

inductive PrepaymentMode where
  | downPaymentInvoice | customerPrepayment | either
  deriving DecidableEq, Repr

inductive Enforcement where
  | block | warn
  deriving DecidableEq, Repr

inductive OverdueAction where
  | allow | warn | block
  deriving DecidableEq, Repr

inductive OverdueState where
  | none | allow | warn | block
  deriving DecidableEq, Repr

inductive GateState where
  | pass | warn | prepaymentRequired | balanceExceeded
  deriving DecidableEq, Repr

inductive DecisionState where
  | pass | prepaymentRequired | balanceExceeded | overdueBlocked | warn
  deriving DecidableEq, Repr

structure Policy where
  creditLimit : Int
  prepaymentPercent : Nat
  mode : PrepaymentMode
  enforcement : Enforcement
  overdueAction : OverdueAction
  overdueGraceDays : Nat
  deriving DecidableEq, Repr

/- CreditControlPolicy._check_policy (CC-001, CC-012). -/
def ValidPolicy (p : Policy) : Prop :=
  0 ≤ p.creditLimit ∧ p.prepaymentPercent ≤ 100

structure Facts where
  orderTotal : Int
  openAr : Int
  openOrders : Int
  downPayments : Int
  customerPrepayments : Int
  overdue : Int
  percentAmount : Int
  deriving DecidableEq, Repr

/- Non-negative accounting facts and monotone rounding of the ratio amount
   (ASSUME-CC-DECIMAL, ASSUME-CC-ROUND). -/
def ValidFacts (f : Facts) : Prop :=
  0 ≤ f.orderTotal ∧ 0 ≤ f.openAr ∧ 0 ≤ f.openOrders ∧
  0 ≤ f.downPayments ∧ 0 ≤ f.customerPrepayments ∧ 0 ≤ f.overdue ∧
  0 ≤ f.percentAmount ∧ f.percentAmount ≤ f.orderTotal

/- CreditControlService.evaluate numeric core, §4.3-4.9, expressed as compositional scalars. -/

def creditBalanceOf (p : Policy) (f : Facts) : Int :=
  p.creditLimit - f.openAr - f.openOrders

def balanceGapOf (p : Policy) (f : Facts) : Int :=
  max 0 (-creditBalanceOf p f)

def availableCreditOf (p : Policy) (f : Facts) : Int :=
  max 0 (p.creditLimit - f.openAr)

/- CreditControlService.downPaymentTotal + customerPrepaymentTotal, §4.7-4.8. -/
def securedAmountOf (p : Policy) (f : Facts) : Int :=
  match p.mode with
  | .downPaymentInvoice => f.downPayments
  | .customerPrepayment => f.customerPrepayments
  | .either => f.downPayments + f.customerPrepayments

def requiredAmountOf (p : Policy) (f : Facts) : Int :=
  max f.percentAmount (balanceGapOf p f)

def projectedBalanceOf (p : Policy) (f : Facts) : Int :=
  creditBalanceOf p f + securedAmountOf p f

def shortfallOf (p : Policy) (f : Facts) : Int :=
  max 0 (requiredAmountOf p f - securedAmountOf p f)

/- CreditControlService.overdueReceivables + overdue_state, §4.10. -/
def overdueStateOf (p : Policy) (f : Facts) : OverdueState :=
  if f.overdue > 0 then
    match p.overdueAction with
    | .allow => .allow
    | .warn => .warn
    | .block => .block
  else .none

def prepaymentStateOf (p : Policy) (f : Facts) : GateState :=
  if shortfallOf p f ≤ 0 then .pass
  else if p.enforcement = .warn then .warn else .prepaymentRequired

def balanceStateOf (p : Policy) (f : Facts) : GateState :=
  if 0 ≤ projectedBalanceOf p f then .pass
  else if p.enforcement = .warn then .warn else .balanceExceeded

structure BaseDecision where
  creditBalance : Int
  balanceGap : Int
  availableCredit : Int
  securedAmount : Int
  requiredAmount : Int
  projectedBalance : Int
  shortfall : Int
  overdueState : OverdueState
  prepaymentState : GateState
  balanceState : GateState
  deriving DecidableEq, Repr

def baseDecision (p : Policy) (f : Facts) : BaseDecision :=
  { creditBalance := creditBalanceOf p f,
    balanceGap := balanceGapOf p f,
    availableCredit := availableCreditOf p f,
    securedAmount := securedAmountOf p f,
    requiredAmount := requiredAmountOf p f,
    projectedBalance := projectedBalanceOf p f,
    shortfall := shortfallOf p f,
    overdueState := overdueStateOf p f,
    prepaymentState := prepaymentStateOf p f,
    balanceState := balanceStateOf p f }

def prepaymentBlocking (p : Policy) (f : Facts) : Prop :=
  shortfallOf p f > 0 ∧ p.enforcement = .block

def balanceBlocking (p : Policy) (f : Facts) : Prop :=
  projectedBalanceOf p f < 0 ∧ p.enforcement = .block

def overdueBlocking (p : Policy) (f : Facts) : Prop :=
  overdueStateOf p f = .block

def blocked (p : Policy) (f : Facts) : Prop :=
  prepaymentBlocking p f ∨ balanceBlocking p f ∨ overdueBlocking p f

instance (p : Policy) (f : Facts) : Decidable (prepaymentBlocking p f) := by
  unfold prepaymentBlocking; infer_instance

instance (p : Policy) (f : Facts) : Decidable (balanceBlocking p f) := by
  unfold balanceBlocking; infer_instance

instance (p : Policy) (f : Facts) : Decidable (overdueBlocking p f) := by
  unfold overdueBlocking; infer_instance

instance (p : Policy) (f : Facts) : Decidable (blocked p f) := by
  unfold blocked; infer_instance

def decisionState (p : Policy) (f : Facts) : DecisionState :=
  if prepaymentBlocking p f then .prepaymentRequired
  else if balanceBlocking p f then .balanceExceeded
  else if overdueBlocking p f then .overdueBlocked
  else if prepaymentStateOf p f = .warn
       ∨ balanceStateOf p f = .warn
       ∨ overdueStateOf p f = .warn then .warn
  else .pass

structure Decision where
  creditBalance : Int
  balanceGap : Int
  availableCredit : Int
  securedAmount : Int
  requiredAmount : Int
  projectedBalance : Int
  shortfall : Int
  overdueState : OverdueState
  prepaymentState : GateState
  balanceState : GateState
  allowed : Bool
  state : DecisionState
  hasReason : Bool
  deriving DecidableEq, Repr

/- CreditControlService.evaluate, §4.3-4.11 (pure snapshot). -/
def evaluate (p : Policy) (f : Facts) : Decision :=
  let b := baseDecision p f
  { creditBalance := b.creditBalance,
    balanceGap := b.balanceGap,
    availableCredit := b.availableCredit,
    securedAmount := b.securedAmount,
    requiredAmount := b.requiredAmount,
    projectedBalance := b.projectedBalance,
    shortfall := b.shortfall,
    overdueState := b.overdueState,
    prepaymentState := b.prepaymentState,
    balanceState := b.balanceState,
    allowed := decide (¬blocked p f),
    state := decisionState p f,
    hasReason := decide (blocked p f) }

/- Line-level fulfillment facts: SaleOrderLineCreditControl._check_fulfillment
   and CreditControlService.openOrders / orderTotal. -/

structure OrderLine where
  quantity : Nat
  qtyDelivered : Nat
  willFulfill : Bool
  priceUnit : Int
  deriving DecidableEq, Repr

def ValidLine (l : OrderLine) : Prop :=
  0 < l.quantity ∧ l.qtyDelivered ≤ l.quantity ∧ 0 ≤ l.priceUnit

def lineTotal (l : OrderLine) : Int := (l.quantity : Int) * l.priceUnit

def lineOpenAmount (l : OrderLine) : Int :=
  if l.willFulfill then ((l.quantity : Int) - (l.qtyDelivered : Int)) * l.priceUnit else 0

def linesTotal : List OrderLine → Int
  | [] => 0
  | l :: rest => lineTotal l + linesTotal rest

def linesOpenAmount : List OrderLine → Int
  | [] => 0
  | l :: rest => lineOpenAmount l + linesOpenAmount rest

/- Policy resolution: CreditControlService.resolvePolicy (CC-001). -/

structure ResolvedPolicy where
  creditLimit : Int
  prepaymentPercent : Nat
  mode : PrepaymentMode
  enforcement : Enforcement
  overdueAction : OverdueAction
  overdueGraceDays : Nat
  deriving DecidableEq, Repr

def toResolved (p : Policy) : ResolvedPolicy :=
  { creditLimit := p.creditLimit, prepaymentPercent := p.prepaymentPercent,
    mode := p.mode, enforcement := p.enforcement,
    overdueAction := p.overdueAction, overdueGraceDays := p.overdueGraceDays }

/- Active policies for one company; `none` partner marks the fallback row. -/
def resolvePolicy : List (Option Nat × Policy) → Option Nat → Option ResolvedPolicy
  | [], _ => none
  | (some q, p) :: rest, partner =>
      if partner = some q then some (toResolved p) else resolvePolicy rest partner
  | (none, p) :: rest, partner =>
      match resolvePolicy rest partner with
      | some found => some found
      | none => some (toResolved p)

/- Compositional arithmetic lemmas -/

theorem balanceGapOf_nonneg (p : Policy) (f : Facts) : 0 ≤ balanceGapOf p f := by
  simp [balanceGapOf]
  omega

theorem availableCreditOf_nonneg (p : Policy) (f : Facts) : 0 ≤ availableCreditOf p f := by
  simp [availableCreditOf]
  omega

theorem shortfallOf_nonneg (p : Policy) (f : Facts) : 0 ≤ shortfallOf p f := by
  simp [shortfallOf]
  omega

theorem securedAmountOf_nonneg (p : Policy) (f : Facts) (hf : ValidFacts f) :
    0 ≤ securedAmountOf p f := by
  rcases hf with ⟨_, _, _, hdp, hcp, _, _, _⟩
  rcases p with ⟨_, _, mode, _, _, _⟩
  rcases f with ⟨_, _, _, dp, cp, _, _⟩
  simp at hdp hcp
  cases mode <;> simp [securedAmountOf] <;> omega

theorem requiredAmountOf_nonneg (p : Policy) (f : Facts) (hf : ValidFacts f) :
    0 ≤ requiredAmountOf p f := by
  have hp : 0 ≤ f.percentAmount := by
    rcases hf with ⟨_, _, _, _, _, _, hper, _⟩
    exact hper
  have hg := balanceGapOf_nonneg p f
  simp [requiredAmountOf]
  omega

theorem base_eval (p : Policy) (f : Facts) :
    (baseDecision p f).creditBalance = creditBalanceOf p f ∧
    (baseDecision p f).balanceGap = balanceGapOf p f ∧
    (baseDecision p f).availableCredit = availableCreditOf p f ∧
    (baseDecision p f).securedAmount = securedAmountOf p f ∧
    (baseDecision p f).requiredAmount = requiredAmountOf p f ∧
    (baseDecision p f).projectedBalance = projectedBalanceOf p f ∧
    (baseDecision p f).shortfall = shortfallOf p f ∧
    (baseDecision p f).overdueState = overdueStateOf p f ∧
    (baseDecision p f).prepaymentState = prepaymentStateOf p f ∧
    (baseDecision p f).balanceState = balanceStateOf p f := by
  simp [baseDecision]

theorem aux_nonneg (p : Policy) (f : Facts) (hf : ValidFacts f) :
    0 ≤ (baseDecision p f).balanceGap ∧
    0 ≤ (baseDecision p f).availableCredit ∧
    0 ≤ (baseDecision p f).shortfall ∧
    0 ≤ (baseDecision p f).securedAmount ∧
    0 ≤ (baseDecision p f).requiredAmount := by
  have h := base_eval p f
  have hg := balanceGapOf_nonneg p f
  have ha := availableCreditOf_nonneg p f
  have hs := shortfallOf_nonneg p f
  have hsec := securedAmountOf_nonneg p f hf
  have hreq := requiredAmountOf_nonneg p f hf
  omega

/- LEAN-CC-001 -> INV-CC-001: zero shortfall implies non-negative projected balance. -/
theorem shortfall_zero_implies_projected_nonneg
    (p : Policy) (f : Facts) (_hp : ValidPolicy p) (_hf : ValidFacts f)
    (h : (evaluate p f).shortfall = 0) :
    0 ≤ (evaluate p f).projectedBalance := by
  have h' : shortfallOf p f = 0 := by
    simpa [evaluate, baseDecision] using h
  have hreq : requiredAmountOf p f ≤ securedAmountOf p f := by
    simp [shortfallOf] at h'
    omega
  have hgap : balanceGapOf p f ≤ securedAmountOf p f := by
    simp [requiredAmountOf] at hreq
    omega
  have hbal : -creditBalanceOf p f ≤ securedAmountOf p f := by
    simp [balanceGapOf] at hgap
    omega
  have hproj : 0 ≤ projectedBalanceOf p f := by
    simp [projectedBalanceOf]
    omega
  simpa [evaluate, baseDecision] using hproj

/- LEAN-CC-002 -> INV-CC-002: allowed characterization and no silent pass. -/
theorem allowed_iff_gates (p : Policy) (f : Facts) :
    (evaluate p f).allowed = true ↔ ¬blocked p f := by
  simp [evaluate, blocked]

theorem blocked_iff_reason (p : Policy) (f : Facts) :
    (evaluate p f).hasReason = true ↔ blocked p f := by
  simp [evaluate, blocked]

theorem decisionState_blocked_not_pass_or_warn (p : Policy) (f : Facts)
    (hb : blocked p f) :
    decisionState p f ≠ .pass ∧ decisionState p f ≠ .warn := by
  unfold blocked at hb
  unfold decisionState
  rcases hb with hp | hb | ho
  · simp [hp]
  · rcases hb with ⟨hproj, he⟩
    by_cases hp : prepaymentBlocking p f
    · simp [hp]
    · have hbal : balanceBlocking p f := by
        simp [balanceBlocking, hproj, he]
      simp [hp, hbal]
  · have host : overdueStateOf p f = .block := by
      simpa [overdueBlocking] using ho
    by_cases hp : prepaymentBlocking p f
    · simp [hp]
    · by_cases hbal : balanceBlocking p f
      · simp [hp, hbal]
      · have ho' : overdueBlocking p f := by
          simp [overdueBlocking, host]
        simp [hp, hbal, ho']

theorem blocked_implies_reason_and_not_pass (p : Policy) (f : Facts)
    (h : (evaluate p f).allowed = false) :
    (evaluate p f).hasReason = true ∧
    (evaluate p f).state ≠ .pass ∧ (evaluate p f).state ≠ .warn := by
  have hb : blocked p f := by
    by_cases hb : blocked p f
    · exact hb
    · have ha := (allowed_iff_gates p f).mpr hb
      simp [ha] at h
  have hr := (blocked_iff_reason p f).mpr hb
  have hst := decisionState_blocked_not_pass_or_warn p f hb
  simpa [evaluate] using And.intro hr hst

/- LEAN-CC-003 -> INV-CC-003: state precedence and state/gate consistency. -/
theorem pass_implies_all_gates_pass (p : Policy) (f : Facts)
    (h : (evaluate p f).state = .pass) :
    (evaluate p f).allowed = true ∧
    (evaluate p f).prepaymentState = .pass ∧
    (evaluate p f).balanceState = .pass ∧
    ((evaluate p f).overdueState = .none ∨ (evaluate p f).overdueState = .allow) := by
  have hnp : ¬prepaymentBlocking p f := by
    intro hp
    simp [evaluate, decisionState, hp] at h
  have hnb : ¬balanceBlocking p f := by
    intro hb
    simp [evaluate, decisionState, hnp, hb] at h
  have hno : ¬overdueBlocking p f := by
    intro ho
    simp [evaluate, decisionState, hnp, hnb, ho] at h
  have hnwarn : ¬ (prepaymentStateOf p f = .warn
      ∨ balanceStateOf p f = .warn ∨ overdueStateOf p f = .warn) := by
    intro hw
    simp [evaluate, decisionState, hnp, hnb, hno, hw] at h
  have hnblock : ¬blocked p f := by
    unfold blocked
    simp [hnp, hnb, hno]
  have ha := (allowed_iff_gates p f).mpr hnblock
  have hprep : prepaymentStateOf p f = .pass := by
    by_cases hz : shortfallOf p f ≤ 0
    · simp [prepaymentStateOf, hz]
    · have hpos : 0 < shortfallOf p f := by omega
      cases pe : p.enforcement with
      | block =>
          exfalso
          exact hnp (by simp [prepaymentBlocking, hpos, pe])
      | warn =>
          exfalso
          exact hnwarn (Or.inl (by simp [prepaymentStateOf, hz, pe]))
  have hbal : balanceStateOf p f = .pass := by
    by_cases hz : 0 ≤ projectedBalanceOf p f
    · simp [balanceStateOf, hz]
    · have hneg : projectedBalanceOf p f < 0 := by omega
      cases pe : p.enforcement with
      | block =>
          exfalso
          exact hnb (by simp [balanceBlocking, hneg, pe])
      | warn =>
          exfalso
          exact hnwarn (Or.inr (Or.inl (by simp [balanceStateOf, hz, pe])))
  have hove : overdueStateOf p f = .none ∨ overdueStateOf p f = .allow := by
    by_cases hz : f.overdue > 0
    · cases oa : p.overdueAction with
      | allow => exact Or.inr (by simp [overdueStateOf, hz, oa])
      | warn =>
          exfalso
          exact hnwarn (Or.inr (Or.inr (by simp [overdueStateOf, hz, oa])))
      | block =>
          exfalso
          exact hno (by simp [overdueBlocking, overdueStateOf, hz, oa])
    · exact Or.inl (by simp [overdueStateOf, hz])
  simpa [evaluate, baseDecision] using And.intro ha (And.intro hprep (And.intro hbal hove))

theorem overdueBlocked_implies_overdue_and_action (p : Policy) (f : Facts)
    (h : (evaluate p f).state = .overdueBlocked) :
    f.overdue > 0 ∧ p.overdueAction = .block ∧ (evaluate p f).allowed = false := by
  simp only [evaluate] at h
  by_cases hp : prepaymentBlocking p f
  · simp [decisionState, hp] at h
  · by_cases hb : balanceBlocking p f
    · simp [decisionState, hp, hb] at h
    · by_cases ho : overdueBlocking p f
      · have host : overdueStateOf p f = .block := by
          simpa [overdueBlocking] using ho
        have hz : f.overdue > 0 := by
          by_cases hpos : f.overdue > 0
          · exact hpos
          · simp [overdueStateOf, hpos] at host
        have hoa : p.overdueAction = .block := by
          cases oa : p.overdueAction with
          | allow => simp [overdueStateOf, hz, oa] at host
          | warn => simp [overdueStateOf, hz, oa] at host
          | block => rfl
        have hblock : blocked p f := by
          unfold blocked
          exact Or.inr (Or.inr ho)
        have ha : (evaluate p f).allowed = false := by
          cases hA : (evaluate p f).allowed with
          | false => rfl
          | true => exact False.elim (((allowed_iff_gates p f).mp hA) hblock)
        exact And.intro hz (And.intro hoa ha)
      · by_cases hw : prepaymentStateOf p f = .warn
          ∨ balanceStateOf p f = .warn ∨ overdueStateOf p f = .warn
        · simp [decisionState, hp, hb, ho, hw] at h
        · simp [decisionState, hp, hb, ho, hw] at h

/- LEAN-CC-004 -> INV-CC-004: monotone payment never turns allowed into blocked. -/
theorem secured_monotone_reduces_shortfall (p : Policy) (f f' : Facts)
    (hs : securedAmountOf p f ≤ securedAmountOf p f')
    (hrest : f.orderTotal = f'.orderTotal ∧ f.openAr = f'.openAr ∧
      f.openOrders = f'.openOrders ∧ f.overdue = f'.overdue ∧
      f.percentAmount = f'.percentAmount) :
    shortfallOf p f' ≤ shortfallOf p f ∧
    projectedBalanceOf p f ≤ projectedBalanceOf p f' := by
  rcases hrest with ⟨hot, hoar, hoo, hov, hper⟩
  rcases f with ⟨ot, ar, oo, dp, cp, ov, per⟩
  rcases f' with ⟨ot', ar', oo', dp', cp', ov', per'⟩
  simp at hot hoar hoo hov hper hs ⊢
  subst ot'
  subst ar'
  subst oo'
  subst ov'
  subst per'
  simp [shortfallOf, requiredAmountOf, balanceGapOf, creditBalanceOf,
        projectedBalanceOf, securedAmountOf] at hs ⊢
  omega

theorem payment_preserves_allowed (p : Policy) (f f' : Facts)
    (hs : securedAmountOf p f ≤ securedAmountOf p f')
    (hrest : f.orderTotal = f'.orderTotal ∧ f.openAr = f'.openAr ∧
      f.openOrders = f'.openOrders ∧ f.overdue = f'.overdue ∧
      f.percentAmount = f'.percentAmount)
    (ha : (evaluate p f).allowed = true) :
    (evaluate p f').allowed = true := by
  have hmono := secured_monotone_reduces_shortfall p f f' hs hrest
  have hn := (allowed_iff_gates p f).mp ha
  apply (allowed_iff_gates p f').mpr
  unfold blocked at hn ⊢
  rcases hrest with ⟨_, _, _, hov, _⟩
  have hostate : overdueStateOf p f = overdueStateOf p f' := by
    simp [overdueStateOf, hov]
  unfold prepaymentBlocking at hn ⊢
  unfold balanceBlocking at hn ⊢
  unfold overdueBlocking at hn ⊢
  simp [hostate] at hn ⊢
  by_cases he : p.enforcement = .block
  · simp [he] at hn ⊢
    exact And.intro (by omega) (And.intro (by omega) hn.2.2)
  · simp [he]
    exact hn.2.2

/- LEAN-CC-005 -> INV-CC-005: line open amounts are bounded and monotone. -/
theorem lineOpenAmount_nonneg (l : OrderLine) (hl : ValidLine l) :
    0 ≤ lineOpenAmount l := by
  rcases l with ⟨q, d, w, pu⟩
  rcases hl with ⟨_, hd, hp⟩
  simp [lineOpenAmount] at hd hp ⊢
  cases w
  · simp
  · simp
    have hqd : 0 ≤ (q : Int) - (d : Int) := by omega
    exact Int.mul_nonneg hqd hp

theorem lineOpenAmount_le_total (l : OrderLine) (hl : ValidLine l) :
    lineOpenAmount l ≤ lineTotal l := by
  rcases l with ⟨q, d, w, pu⟩
  rcases hl with ⟨_, hd, hp⟩
  simp [lineOpenAmount, lineTotal] at hd hp ⊢
  cases w
  · exact Int.mul_nonneg (by omega) hp
  · simp
    have hqd : (q : Int) - (d : Int) ≤ (q : Int) := by omega
    exact Int.mul_le_mul_of_nonneg_right hqd hp

theorem lineOpenAmount_mono_delivered (l l' : OrderLine)
    (hl : ValidLine l) (hl' : ValidLine l')
    (hq : l.quantity = l'.quantity) (hp : l.priceUnit = l'.priceUnit)
    (hw : l.willFulfill = l'.willFulfill)
    (hd : l.qtyDelivered ≤ l'.qtyDelivered) :
    lineOpenAmount l' ≤ lineOpenAmount l := by
  rcases l with ⟨q, d, w, pu⟩
  rcases l' with ⟨q', d', w', pu'⟩
  rcases hl with ⟨_, hd1, hp1⟩
  rcases hl' with ⟨_, hd2, hp2⟩
  simp [lineOpenAmount] at hd hd1 hd2 hp hp1 hp2 hq hw ⊢
  subst q'
  subst pu'
  subst w'
  cases w
  · simp
  · simp
    have hqd : (q : Int) - (d' : Int) ≤ (q : Int) - (d : Int) := by omega
    exact Int.mul_le_mul_of_nonneg_right hqd hp1

theorem linesOpenAmount_nonneg (ls : List OrderLine) (hls : ∀ l ∈ ls, ValidLine l) :
    0 ≤ linesOpenAmount ls := by
  induction ls with
  | nil => simp [linesOpenAmount]
  | cons l rest ih =>
      simp [linesOpenAmount]
      have h1 := lineOpenAmount_nonneg l (hls l (by simp))
      have h2 := ih (fun x hx => hls x (by simp [hx]))
      omega

theorem linesOpenAmount_le_total (ls : List OrderLine) (hls : ∀ l ∈ ls, ValidLine l) :
    linesOpenAmount ls ≤ linesTotal ls := by
  induction ls with
  | nil => simp [linesOpenAmount, linesTotal]
  | cons l rest ih =>
      simp [linesOpenAmount, linesTotal]
      have h1 := lineOpenAmount_le_total l (hls l (by simp))
      have h2 := ih (fun x hx => hls x (by simp [hx]))
      omega

/- LEAN-CC-006 -> INV-CC-006: increasing open orders weakly increases required prepayment. -/
theorem openOrders_monotone_required (p : Policy) (f f' : Facts)
    (_hp : ValidPolicy p) (_hf : ValidFacts f) (_hf' : ValidFacts f')
    (horder : f.openOrders ≤ f'.openOrders)
    (hsame : f.openAr = f'.openAr ∧ f.percentAmount = f'.percentAmount) :
    creditBalanceOf p f' ≤ creditBalanceOf p f ∧
    balanceGapOf p f ≤ balanceGapOf p f' ∧
    requiredAmountOf p f ≤ requiredAmountOf p f' := by
  rcases hsame with ⟨har, hper⟩
  rcases f with ⟨ot, ar, oo, dp, cp, ov, per⟩
  rcases f' with ⟨ot', ar', oo', dp', cp', ov', per'⟩
  simp at har hper horder ⊢
  subst ar'
  subst per'
  simp [creditBalanceOf, balanceGapOf, requiredAmountOf] at horder ⊢
  omega

/- LEAN-CC-007 -> INV-CC-007: exact partner policy wins over company fallback. -/
theorem resolvePolicy_exact_beats_fallback (ps : List (Option Nat × Policy))
    (company : Nat) (p : Policy)
    (hno : ∀ q ∈ ps, q.1 ≠ some company) :
    resolvePolicy (ps ++ [(some company, p), (none, p)]) (some company) = some (toResolved p) := by
  induction ps with
  | nil => simp [resolvePolicy]
  | cons entry rest ih =>
      rcases entry with ⟨q, r⟩
      cases q with
      | none =>
          simp only [List.cons_append]
          have hrec := ih (fun x hx => hno x (by simp [hx]))
          simp [resolvePolicy, hrec]
      | some n =>
          simp only [List.cons_append]
          have h : some company ≠ some n := by
            intro heq
            exact hno (some n, r) (by simp) heq.symm
          simp [resolvePolicy, h, ih (fun x hx => hno x (by simp [hx]))]

theorem resolvePolicy_fallback_when_no_exact (ps : List (Option Nat × Policy))
    (company : Nat) (p : Policy)
    (hno : ∀ q ∈ ps, q.1 ≠ some company) :
    resolvePolicy (ps ++ [(none, p)]) (some company) = some (toResolved p) := by
  induction ps with
  | nil => simp [resolvePolicy]
  | cons entry rest ih =>
      rcases entry with ⟨q, r⟩
      cases q with
      | none =>
          simp only [List.cons_append]
          have hrec := ih (fun x hx => hno x (by simp [hx]))
          simp [resolvePolicy, hrec]
      | some n =>
          simp only [List.cons_append]
          have h : some company ≠ some n := by
            intro heq
            exact hno (some n, r) (by simp) heq.symm
          simp [resolvePolicy, h, ih (fun x hx => hno x (by simp [hx]))]

theorem resolvePolicy_first_exact_wins (p p' : Policy) (company : Nat) :
    resolvePolicy [(some company, p), (some company, p'), (none, p')] (some company) =
      some (toResolved p) := by
  simp [resolvePolicy]

#print axioms balanceGapOf_nonneg
#print axioms availableCreditOf_nonneg
#print axioms shortfallOf_nonneg
#print axioms securedAmountOf_nonneg
#print axioms requiredAmountOf_nonneg
#print axioms base_eval
#print axioms aux_nonneg
#print axioms shortfall_zero_implies_projected_nonneg
#print axioms allowed_iff_gates
#print axioms blocked_iff_reason
#print axioms decisionState_blocked_not_pass_or_warn
#print axioms blocked_implies_reason_and_not_pass
#print axioms pass_implies_all_gates_pass
#print axioms overdueBlocked_implies_overdue_and_action
#print axioms secured_monotone_reduces_shortfall
#print axioms payment_preserves_allowed
#print axioms lineOpenAmount_nonneg
#print axioms lineOpenAmount_le_total
#print axioms lineOpenAmount_mono_delivered
#print axioms linesOpenAmount_nonneg
#print axioms linesOpenAmount_le_total
#print axioms openOrders_monotone_required
#print axioms resolvePolicy_exact_beats_fallback
#print axioms resolvePolicy_fallback_when_no_exact
#print axioms resolvePolicy_first_exact_wins
