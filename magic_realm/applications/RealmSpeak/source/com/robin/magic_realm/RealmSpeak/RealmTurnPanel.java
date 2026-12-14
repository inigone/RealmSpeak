package com.robin.magic_realm.RealmSpeak;

import java.awt.*;
import java.awt.event.*;
import java.util.*;

import javax.swing.*;
import javax.swing.Timer;
import javax.swing.event.ChangeEvent;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;

import com.robin.game.objects.GameObject;
import com.robin.general.swing.*;
import com.robin.general.util.RandomNumber;
import com.robin.magic_realm.components.*;
import com.robin.magic_realm.components.attribute.*;
import com.robin.magic_realm.components.attribute.DayAction.ActionId;
import com.robin.magic_realm.components.quest.CharacterActionType;
import com.robin.magic_realm.components.quest.GamePhaseType;
import com.robin.magic_realm.components.quest.requirement.QuestRequirementParams;
import com.robin.magic_realm.components.swing.*;
import com.robin.magic_realm.components.store.GuildOperationsManager;
import com.robin.magic_realm.components.store.GuildStore;
import com.robin.magic_realm.components.table.Loot;
import com.robin.magic_realm.components.utility.*;
import com.robin.magic_realm.components.wrapper.*;
import com.robin.magic_realm.components.wrapper.CharacterWrapper.ActionState;

/**
 * This class will handle a getCharacter() turn.  It will allow the player to process each action in order, and handle the
 * various situations (ie., blocking, luring, hide rolls, etc.)
 */
public class RealmTurnPanel extends CharacterFramePanel {
	
	public static final String TAB_NAME = "Your Turn";
	public static final String PLAY_NEXT = "Play Next";
	public static final String PLAY_ALL = "Play All";

	private GameWrapper game;
	private int month;
	private RealmCalendar calendar;
	private SpellMasterWrapper spellMaster;

	private ActionRowTableModel model;
	private JTable actionTable;

	private ArrayList<ActionRow> actionRows;
	private int currentActionRow;
	
	private JPanel top;
	private CharacterActionControlManager acm;
	private JToolBar actionToolBar;
	
	private FlashingButton playNextButton;
	private JButton playAllButton;
	private JButton postponeTurnButton ; // Swordsman's ability
	private JButton cancelActionButton;
	private JButton ditchFollowersButton;
	private JButton landButton; // only when Timeless Jewel is in play, and you are flying
	
	private JButton openButton; // for opening crypt, or vault
	private JButton pickupItemButton;
	private JButton dropInventoryButton; // for dropping items in the clearing
	private JButton abandonInventoryButton;
	private FlashingButton finishedPlayButton;
	
	private boolean isFollowing;
	
	private ArrayList<CharacterWrapper> actionFollowers;
	// TEMP-DEBUG: last-logged state of the release-batch gate below, so the polling loop only logs
	// on an actual change instead of every updateControls() tick.
	private Boolean lastLoggedBatchGateOpen = null;
	
	private PhaseManager phaseManager;
	private JLabel blockWarningLabel;
	
	private boolean getsTurn; // If you are blocked before your turn starts, then you do NOT get a turn, and do NOT summon monsters
	
	private HostPrefWrapper hostPrefs;
	
	private Timer activatePlayNextTimer = null;
	private boolean wasAwaitingPrePhase = false;
	private boolean wasAwaitingInPhase = false;
	private ActionListener activatePlayNextListener = new ActionListener() {
		public void actionPerformed(ActionEvent ev) {
			activatePlayNextTimer = (Timer)ev.getSource();
			playNextButton.setEnabled(true);
			playNextButton.setFlashing(true);
			playNextButton.setText(PLAY_NEXT);
			activatePlayNextTimer.stop();
			activatePlayNextTimer.removeActionListener(activatePlayNextListener);
			activatePlayNextTimer = null;
		}
	};

	public RealmTurnPanel(CharacterFrame parentFrame,GameWrapper game,HostPrefWrapper hostPrefs) {
		super(parentFrame);
		this.game = game;
		this.month = game.getMonth();
		this.actionFollowers = getCharacter().getActionFollowers();
		this.spellMaster = SpellMasterWrapper.getSpellMaster(game.getGameObject().getGameData());
		this.phaseManager = getCharacter().getPhaseManager(false);
		this.hostPrefs = hostPrefs;
		calendar = RealmCalendar.getCalendar(game.getGameObject().getGameData());
		updatePhaseManagerCurrentLocation();
		
		initActionRows();
		initComponents();
		
		getsTurn = !getCharacter().isBlocked();
		
		if (getCharacter().canDoDaytimeRecord()) {
			startDaytimeRecord();
			ArrayList<String> actionList = getCharacter().getList(getCharacter().getCurrentDayKey()+"P");
			if (actionList != null) {
				int numberOfActionsTaken = actionList.size();
				getCharacter().addLostPhases(numberOfActionsTaken);
			}
		}
		
		if (getCharacter().isSleep()) {
			JOptionPane.showMessageDialog(
					getMainFrame(),
					"The "+getCharacter().getGameObject().getName()+" is sleeping.  Check log for reason.",
					"Sleeping",JOptionPane.INFORMATION_MESSAGE);
		}
		
		if (getGameHandler().isOption(RealmSpeakOptions.TURN_END_RESULTS)) {
			String clientName = getGameHandler().getClient().getClientName();
			if (!game.isClientTakenTurn(clientName)) {
				game.addClientTakenTurn(clientName);
				ArrayList<GameObject> list = game.getRegeneratedDenizens();
				if (list!=null) {
					RealmObjectPanel panel = new RealmObjectPanel();
					panel.addObjects(list);
					JScrollPane sp = new JScrollPane(panel);
					ComponentTools.lockComponentSize(sp,400,300);
					JOptionPane.showMessageDialog(getGameHandler().getMainFrame(),sp,"Regenerated this turn",JOptionPane.PLAIN_MESSAGE,null);
				}
			}
		}
		updateNextPendingAction();
		SwingUtilities.invokeLater(new Runnable() {
			public void run() {
				showFollowers();
			}
		});
	}
	private void updateNextPendingAction() {
		ActionRow next = nextAction();
		getCharacter().setNextPendingAction(next==null?null:next.getAction());
	}
	private void updatePhaseManagerCurrentLocation() {
		TileLocation current = getCharacter().getCurrentLocation();
		phaseManager.updateClearing(current,true);
	}
	private static final Font titleFont = new Font("dialog",Font.BOLD,12);
	private static final Font followFont = new Font("dialog",Font.PLAIN,12);
	public void showFollowers() {
		if (actionFollowers.size()>0) {
			Box box = Box.createVerticalBox();
			Box line = Box.createHorizontalBox();
			JLabel label = new JLabel("The "+getCharacter().getGameObject().getName()+" seems to be being followed by:");
			label.setFont(titleFont);
			line.add(label);
			line.add(Box.createHorizontalGlue());
			box.add(line);
			for (CharacterWrapper follower:actionFollowers) {
				RealmComponent rc = RealmComponent.getRealmComponent(follower.getGameObject());
				label = new JLabel("The "+follower.getGameObject().getName(),rc.getSmallIcon(),SwingConstants.LEADING);
				label.setFont(followFont);
				line = Box.createHorizontalBox();
				line.add(Box.createHorizontalStrut(20));
				line.add(label);
				line.add(Box.createHorizontalGlue());
				box.add(line);
			}
			JOptionPane.showMessageDialog(getGameHandler().getMainFrame(),box,getCharacter().getGameObject().getName()+" is being Followed!",JOptionPane.WARNING_MESSAGE);
		}
	}
	private ActionRow initActionRow(String action,String actionTypeCode) {
		ActionRow ar = new ActionRow(this,getCharacter(),action,actionTypeCode,isFollowing);
		ActionId actionId = CharacterWrapper.getIdForAction(action);
		if (actionId==ActionId.Follow) {
			// Ignore follow action, except to tag as a follower
			isFollowing = true;
			ar.setCompleted(true);
			actionRows.add(ar);
		}
		else {
			if (actionId == ActionId.Rest) {
				// Rests are special, because they work better in groups
				ActionRow lastActionRow = getLastActionRow();
				if (lastActionRow!=null && lastActionRow.isPending() && lastActionRow.getAction().equals(DayAction.REST_ACTION.getCode())) {
					lastActionRow.incrementCount();
					ar = null;
				}
			}
			if (ar!=null) {
				actionRows.add(ar);
				if (actionId == ActionId.Move
						|| actionId == ActionId.Fly
						|| actionId == ActionId.EnhPeer
						|| actionId == ActionId.RemSpell) {
					
					if (actionId==ActionId.Move && action.indexOf('!')==1) {
						ar.setPonyLock(true);
					}
					
					// Deduce clearing info from action (don't use clearingPlot!)
					TileLocation tl = ClearingUtility.deduceLocationFromAction(getGameHandler().getClient().getGameData(),action);
					if (actionId==ActionId.Fly) {
						tl.setFlying(true);
					}
					ar.setLocation(tl);
				}
			}
		}
		return ar;
	}
	private void initActionRows() {
		// Do this first thing, in case no orders were submitted
		(new ActionRow(this,getCharacter(),null,null,false)).checkSleep();
			
		// Now init
		ActionRow.askAboutAbandoningFollowers = true;
		actionRows = new ArrayList<>();
		ArrayList<String> actions = getCharacter().getCurrentActions();
		if (actions!=null) {
			ArrayList<String> actionTypeCodes = getCharacter().getCurrentActionTypeCodes();
			ArrayList<String> actionTypeValids = (ArrayList<String>) getCharacter().getCurrentActionValids();
			if (actionTypeCodes==null) {
				actionTypeCodes = new ArrayList<>();
			}
			isFollowing = false; // followers are exempt from blocking rules because the action is simultaneous with the guide.
			for (int i=0;i<actions.size();i++) {
				String action = actions.get(i);
				String actionTypeCode = actionTypeCodes.get(i);
				ActionRow ar = initActionRow(action,actionTypeCode);
				if (actionTypeValids.get(i) == "F" && ar!=null) {
					ar.setInvalidPlannedPhase();
				}
				if (ar!=null && !ar.isFollow()) {
					CharacterWrapper.ActionState state = getCharacter().getStateForAction(action,i);
					ar.setActionState(state);
					if (state!=ActionState.Pending) {
						ar.setResult(getCharacter().getMessageForAction(i));
						ar.setRoller(getCharacter().getRollerForAction(i));
					}
				}
			}
		}
	}
	private boolean isAwaitingFollowersWeatherFatigue() {
		for (CharacterWrapper follower:actionFollowers) {
			if (follower.getWeatherFatigue()>0) {
				return true;
			}
		}
		return false;
	}
	public boolean isAwaitingReactDecision() {
		return isAwaitingReactDecision(false,null);
	}
	public boolean isAwaitingReactDecision(boolean interruptMovement, TileLocation loc) {
		if (getCharacter().getNeedsBlockEvaluation() || getCharacter().getGameObject().hasThisAttribute(Constants.MEDITATE_NO_BLOCKING)) return false;
		if (getRealmComponent().isPlayerControlledLeader() && !getCharacter().isMinion() && !getCharacter().isSleep() && !getCharacter().getGameObject().hasThisAttribute(Constants.BLINDING_LIGHT)) {
			blockWarningLabel.setText("");
			if (!getCharacter().isBlocked() && (interruptMovement || getCharacter().hasDoneActionsToday())) {
				TileLocation current;
				if (loc!=null) {
					current = loc;
				} else {
					current = getCharacter().getCurrentLocation();
				}
				if (current!=null && current.isInClearing()) {
					for (RealmComponent rc:current.clearing.getClearingComponents()) {
						if (!rc.getGameObject().equals(getCharacter().getGameObject()) && (rc.isPlayerControlledLeader())) {
							CharacterWrapper target = new CharacterWrapper(rc.getGameObject());
							// TBD(5): The gate below should be rewritten using named booleans for each
							// condition before the if-statement. Example:
							//   boolean canReact = target.isReacting() && !target.getGameObject().hasThisAttribute(Constants.MEDITATE_NO_BLOCKING);
							//   boolean notMistImmune = !target.isMistLike() && (!getCharacter().isMistLike() || target.getGameObject().hasThisAttribute(Constants.IGNORE_MIST_LIKE));
							//   boolean notExcluded = !target.isMinion() && !target.isSleep();
							//   boolean sizeAllows = (target.getTransmorph()==null && !target.getGameObject().hasThisAttribute(Constants.SMALL))
							//       || (target.getTransmorph()!=null && !target.getTransmorph().hasThisAttribute(Constants.SMALL))
							//       || !hostPrefs.hasPref(Constants.HOUSE3_SMALL_MONSTERS);
							//   if (canReact && notMistImmune && notExcluded && sizeAllows) { ...
							// Apply this pattern everywhere similar compound conditions appear in this file and ActionRow.
							if (target.isReacting() && !target.getGameObject().hasThisAttribute(Constants.MEDITATE_NO_BLOCKING) && !target.isMistLike() && (!getCharacter().isMistLike() || target.getGameObject().hasThisAttribute(Constants.IGNORE_MIST_LIKE)) && !target.isMinion() && !target.isSleep()
									&& ((target.getTransmorph()==null && !target.getGameObject().hasThisAttribute(Constants.SMALL)) || ((target.getTransmorph()!=null && !target.getTransmorph().hasThisAttribute(Constants.SMALL))) || !hostPrefs.hasPref(Constants.HOUSE3_SMALL_MONSTERS))) {
								if (!getCharacter().isHidden() || target.foundHiddenEnemy(getCharacter().getGameObject())) {
									if (!target.hasReactDecision(getCharacter().getGameObject())) {
										blockWarningLabel.setText(target.getGameObject().getName()+" is blocking.  Awaiting decision...");
										return true;
									}
								}
							}
						}
					}
				}
			}
		}
		return false;
	}
	
	public boolean isAwaitingInterruptionDecision() {
		return isAwaitingInterruptionDecision(true);
	}
	
	// isAwaitingPrePhaseDecision() drives the wasAwaitingPrePhase falling-edge auto-advance: it returns true
	// if any player-controlled leader in the phasing character's clearing still has an unresolved pre-phase
	// flag. When updateControls() detects a true→false transition (all dialogs resolved), it fires playNext()
	// via invokeLater so the action executes automatically without requiring the user to click Play Next again.
	// Only meaningful for the phasing character; non-phasing chars return false immediately.
	private boolean isAwaitingPrePhaseDecision() {
		if (!getCharacter().isPlayingTurn()) return false;
		TileLocation current = getCharacter().getCurrentLocation();
		if (current == null || !current.isInClearing()) return false;
		for (RealmComponent rc : current.clearing.getClearingComponents()) {
			CharacterWrapper cw = new CharacterWrapper(rc.getGameObject());
			if (!rc.isPlayerControlledLeader() && !cw.isMinion()) continue;
			if (cw.getNeedsPrePhaseActivityDecision()) return true;
		}
		return false;
	}

	// isAwaitingInPhaseDecision() drives the wasAwaitingInPhase falling-edge auto-advance: it returns true
	// while any follower in the phasing guide's follower tree still has an unresolved in-phase flag. When
	// all clear, updateControls() fires playNext() so the guide's parked action executes automatically.
	private boolean isAwaitingInPhaseDecision() {
		if (!getCharacter().isPlayingTurn()) return false;
		return anyInPhaseDecisionPending(getCharacter());
	}

	private boolean anyInPhaseDecisionPending(CharacterWrapper guide) {
		for (CharacterWrapper follower : guide.getActionFollowers()) {
			if (follower.getNeedsInPhaseActivityDecision()) return true;
			if (anyInPhaseDecisionPending(follower)) return true;
		}
		return false;
	}

	// isAwaitingPostPhaseDecision() drives the wasAwaitingPostPhase falling-edge auto-advance. Scans the
	// phasing character's current clearing (which is the post-action clearing — the same location checked
	// by the post-phase pending guard in ActionRow.process()) for any individual whose post-phase dialog
	// is still unresolved. When all flags clear, the falling-edge fires playNext() for the next action.
	private boolean isAwaitingPostPhaseDecision() {
		if (!getCharacter().isPlayingTurn()) return false;
		// PCT-Flow: step 7 hasn't even run yet for the phase currently reflected by
		// getNumberOfPerformedActionPhasesToday() — treat that the same as "still awaiting" so a
		// released-follower batch (step 9-10) can't race ahead of this phase's own post-phase
		// distribution. Without this, a re-entrant updateControls() call triggered mid-process() (before
		// ActionRow.triggerPostPhaseFor() has run for this phase) would see nobody flagged yet and
		// wrongly conclude post-phase was already clear. See Phasing_Character_Turn_Flow.txt.
		// isMinion() excluded: ActionRow.triggerPostPhaseFor() bails out before stamping for minions
		// (they have no independent post-phase activity), so they'd never satisfy this check otherwise.
		if (!getCharacter().isMinion()
				&& getCharacter().getPostPhaseActivityActionCount() != getCharacter().getNumberOfPerformedActionPhasesToday()) {
			return true;
		}
		return ActionRow.isAnyoneAwaitingPostPhaseDecisionAt(getCharacter().getCurrentLocation());
	}

	public boolean hasPendingActionsAfterCurrent() {
		for (int i = currentActionRow + 1; i < actionRows.size(); i++) {
			if (actionRows.get(i).isPending()) return true;
		}
		return false;
	}

	public boolean isAwaitingInterruptionDecision(boolean evaluateReactions) {
		if (getRealmComponent().isPlayerControlledLeader() && getCharacter().isPlayingTurn()) {
			blockWarningLabel.setText("");
			TileLocation current = getCharacter().getCurrentLocation();
			if (current!=null && current.isInClearing()) {
				for (RealmComponent rc:current.clearing.getClearingComponents()) {
					if (rc.isPlayerControlledLeader()) {
						CharacterWrapper target = new CharacterWrapper(rc.getGameObject());
						// Pre-phase pending check: if any character in the clearing has an unresolved pre-phase
						// flag, show a waiting message on the phasing character's frame and treat it as a
						// locked interruption so Play All is disabled until all dialogs have been dismissed.
						if (target.getNeedsPrePhaseActivityDecision()) {
							blockWarningLabel.setText(target.getGameObject().getName()+" - Pre-Phase Activities pending...");
							return true;
						}
						if (target.getNeedsPostPhaseActivityDecision()) {
							blockWarningLabel.setText(target.getGameObject().getName()+" - Post-Phase Activities pending...");
							return true;
						}
						if (!rc.getGameObject().equals(getCharacter().getGameObject())) {
							if (target.isReacting() && !target.isMinion()
									&& (target.getNeedsPlayColorChitInterruptPhaseBeginningDecision() && !target.hasColorChitInterruptPhaseBeginningDecision(getCharacter().getGameObject())
									|| target.getNeedsPlayColorChitInterruptPhaseEndDecision() && !target.hasColorChitInterruptPhaseEndDecision(getCharacter().getGameObject()))) {
								blockWarningLabel.setText(target.getGameObject().getName()+" is reacting.  Awaiting decision...");
								return true;
							}
						}
					}
				}
			}
		}
		if (evaluateReactions && getCharacter().getNeedsBlockEvaluation()) {
			ArrayList<GameObject> livingCharacters = RealmUtility.getLivingCharacters(getCharacter().getGameData());
			getCharacter().setNeedsBlockEvaluation(false);
			for (GameObject livingCharacter : livingCharacters) {
				if (hostPrefs.hasPref(Constants.OPT_BLOCKING_PHASES)) {
					new CharacterWrapper(livingCharacter).removeAllReactDecisions();
				}
				new CharacterWrapper(livingCharacter).setInterruptPhaseDecision(false);
				getGameHandler().updateCharacterFramesWithoutMap();
			}
		}
		return false;
	}
	
	public boolean isAwaitingReactions() {
		return /*isAwaitingReactDecision(true,null) ||*/ isAwaitingInterruptionDecision(false);
	}
	
	public void updateControls() {
		TileLocation current = getCharacter().getCurrentLocation();
		// Re-sync from the shared, network-synced CharacterWrapper on every tick: a follower's voluntary
		// stop-following (or a remote ditch) is set on THEIR own client, not this guide's, so the cached
		// actionFollowers field (only refreshed at construction and after doAbandonActionFollowers()) can
		// go stale and keep showing an already-departed follower as a Ditch Follower candidate.
		actionFollowers = getCharacter().getActionFollowers();

		boolean waitingForSingleButton = getCharacterFrame().isWaitingForSingleButton();
		// isAwaitingInterruptionDecision() is pre-evaluated (not short-circuited by ||) so that blockWarningLabel
		// is always refreshed on every updateControls() call. If left inside the || expression, a true
		// waitingForSingleButton would short-circuit the call entirely and the "pending..." label would never
		// update while a mandatory SingleButton is also active (e.g. during the phasing char's Done button).
		boolean awaitingInterruption = isAwaitingInterruptionDecision();
		// REMOVED: isAwaitingReactDecision() gating — this call and its sister occurrences in isAwaitingReactions(),
		// the wasAwaitingPrePhase auto-advance guard, the playNextButton listener, and the playAll() loop are all
		// commented out inline (/*isAwaitingReactDecision()*/). The method detected pending block decisions set by
		// the old Block Now button flow. Since blocking is being reimplemented as part of the post-phase dialog
		// system, all gates on block decisions are disabled until that work is complete.
		boolean controlsLocked = /*isAwaitingReactDecision() ||*/ waitingForSingleButton || awaitingInterruption;
		
		boolean playedAnAction = actionRows.size()>0 && !(actionRows.get(0)).isPending();
		
		boolean areActionFollowersToLeaveBehind = false;
		if (getCharacter().isHidden()) {
			for (CharacterWrapper follower:actionFollowers) {
				if (!follower.foundHiddenEnemy(getCharacter().getGameObject())) {
					areActionFollowersToLeaveBehind = true;
					break;
				}
			}
		}
		String me = getCharacter().getPlayerName();
		boolean haveFollowersThatHaveWeatherFatigue = isAwaitingFollowersWeatherFatigue();
		boolean beingFollowedByOtherPlayers = false;
		for (CharacterWrapper follower:actionFollowers) {
			if (!follower.getPlayerName().equals(me)) {
				beingFollowedByOtherPlayers = true;
				break;
			}
		}
		if (haveFollowersThatHaveWeatherFatigue) {
			playNextButton.setText("Followers Exhausting...");
			playAllButton.setText(PLAY_ALL+" (Followers Exhausting...)");
		} else {
			playNextButton.setText(PLAY_NEXT);
			playAllButton.setText(PLAY_ALL);
		}
		
		boolean actionsLeft = isNextAction();

		// TBD(8): When the character becomes blocked (getCharacter().isBlocked()), their turn
		// should auto-complete without requiring the player to click through remaining action rows
		// or click Done. In updateControls(), detect isBlocked() and call turnDone() automatically
		// (guarded so it only fires once). All pending action rows should be marked cancelled/blocked
		// and the Done button should not be shown. This mirrors how sleeping/blocked characters
		// already have their actions skipped in ActionRow.process() — the turn-end step just needs
		// to follow automatically rather than waiting for user input.
		boolean nowAwaitingPrePhase = isAwaitingPrePhaseDecision();
		if (wasAwaitingPrePhase && !nowAwaitingPrePhase && getCharacter().isPlayingTurn()
				&& actionsLeft && !waitingForSingleButton && activatePlayNextTimer == null
				/*&& !isAwaitingReactDecision()*/) {
			wasAwaitingPrePhase = false;
			SwingUtilities.invokeLater(() -> playNext(false));
		} else {
			wasAwaitingPrePhase = nowAwaitingPrePhase;
		}

		// IN-PHASE AUTO-ADVANCE: the guide's Rest/Alert/Hide/Spell row is parked by handleInPhase() while its
		// followers still have unresolved in-phase flags. When the last follower submits (true→false edge),
		// fire playNext() so the guide's action executes automatically without a manual Play Next click.
		boolean nowAwaitingInPhase = isAwaitingInPhaseDecision();
		if (wasAwaitingInPhase && !nowAwaitingInPhase && getCharacter().isPlayingTurn()
				&& actionsLeft && !waitingForSingleButton && activatePlayNextTimer == null) {
			wasAwaitingInPhase = false;
			SwingUtilities.invokeLater(() -> playNext(false));
		} else {
			wasAwaitingInPhase = nowAwaitingInPhase;
		}

		// POST-PHASE AUTO-ADVANCE REMOVED: Unlike pre-phase (which auto-advances to the next action once all
		// pre-phase dialogs are resolved), post-phase does NOT auto-advance. After the phasing character's
		// action executes and any post-phase dialogs are shown, the user must explicitly click Play Next.
		// Auto-advancing here caused "Play Next acting like Play All" — every post-phase dialog resolve
		// immediately triggered the next action without user intent. The pending check at the top of
		// ActionRow.process() already blocks the next action until post-phase is cleared.

		// PCT-Flow: batchGateOpen implements the step 8 -> step 9 gate for Batch-NLF-1 (mid-day
		// ditch/voluntary-stop/mechanical-drop batches) — processReleasedFollowerBatch() below may only
		// proceed once the PC's own post-phase (step 7-8) has genuinely settled. This does NOT handle
		// Batch-NLF-End (step 15) — that must wait for the PC to actually click Done (step 13), not just
		// for actionsLeft to go false (which happens as soon as the last row is exhausted, possibly
		// before the human clicks anything) — see turnDone() for that trigger instead.
		// RELEASED-FOLLOWER BATCH TRIGGER: unlike the auto-advance above, this does NOT advance to the
		// next action — it only performs silent background bookkeeping (processing any released-follower
		// batch's shared summon check), so it is safe as a LEVEL check (re-checked every tick), not an
		// edge-triggered one. A falling edge would miss the case where post-phase was never triggered at
		// all for this phase (no one ever became "awaiting"), which must still process immediately.
		// processReleasedFollowerBatch() is self-guarding (idempotent once already run for a given
		// phase), so calling it on every qualifying tick is safe, and must run regardless of whether the
		// guide has more actions left today — a mid-day voluntary-stop/ditch batch has to resolve as soon
		// as ITS phase's post-phase clears, not wait for the guide's whole day to finish.
		boolean isPlaying = getCharacter().isPlayingTurn();
		boolean awaitingPostPhase = isAwaitingPostPhaseDecision();
		boolean batchGateOpen = isPlaying && !awaitingPostPhase;
		if (lastLoggedBatchGateOpen == null || lastLoggedBatchGateOpen.booleanValue() != batchGateOpen) {
			DebugUtility.diag("[IPD] updateControls batch-gate char=" + getCharacter().getGameObject().getName()
				+ " isPlaying=" + isPlaying + " awaitingPostPhase=" + awaitingPostPhase
				+ " -> gateOpen=" + batchGateOpen);
			lastLoggedBatchGateOpen = batchGateOpen;
		}
		if (batchGateOpen) {
			ActionRow.processReleasedFollowerBatch(getCharacter(), getGameHandler(), "Batch-NLF-1");
		}

		playNextButton.setEnabled(actionsLeft && !waitingForSingleButton && activatePlayNextTimer==null && !haveFollowersThatHaveWeatherFatigue);
		playNextButton.setFlashing(playNextButton.isEnabled());
		// Play All re-enabled: it runs the same playNext(true) loop as before, but the loop's
		// isAwaitingInterruptionDecision() check (re-evaluated before every iteration) now also
		// covers interphase-dialogs pre/post-phase decisions, so the loop naturally halts at the
		// first unresolved ID interrupt — same as if the player had clicked Play Next repeatedly
		// and stopped there. Disabled here (like Play Next) whenever an interrupt is already pending,
		// so a click can't silently no-op.
		playAllButton.setEnabled(actionsLeft && !waitingForSingleButton && activatePlayNextTimer==null && !haveFollowersThatHaveWeatherFatigue && !awaitingInterruption);
		// A character who followed today (still following, ditched, or voluntarily stopped) never gets
		// manual access to Done — getCharacterImFollowing() stays non-null all day once the single Follow
		// action is recorded (the record is never cleared), so this excludes ex-followers too. Their turn
		// close is entirely automatic via ActionRow.processReleasedFollowerBatch()/turnDone(false); allowing
		// a manual click here raced with that automatic completion and caused a double EOCTMS (Bug 6).
		boolean isFollowerToday = getCharacter().getCharacterImFollowing()!=null;
		finishedPlayButton.setEnabled(!isFollowerToday && !controlsLocked && !actionsLeft && (current==null || (!current.isBetweenClearings() && !current.isBetweenTiles())));
		finishedPlayButton.setFlashing(finishedPlayButton.isEnabled());

		if (playNextButton.isEnabled()) makeDefault(playNextButton);
		if (finishedPlayButton.isEnabled()) makeDefault(finishedPlayButton);
		
//		// REMOVED: Follower wait timer — when a character was being followed by another player, Play Next
//		// was disabled and relabelled "Wait...." for 5 seconds to give the follower's Stop Following button
//		// time to appear and be clicked before the leader's action executed. This artificial delay is
//		// replaced by the pre-phase dialog system, which explicitly notifies followers and waits for their
//		// dialog to be resolved before the action proceeds. The timer and activatePlayNextListener are kept
//		// in the class but this activation block is commented out.
//		if (playNextButton.isEnabled() && beingFollowedByOtherPlayers) {
//			playNextButton.setText("Wait....");
//			playNextButton.setEnabled(false);
//			playNextButton.setFlashing(false);
//			activatePlayNextTimer = new Timer(5000,activatePlayNextListener);
//			activatePlayNextTimer.start();
//		}
			
		boolean canPostpone = getCharacter().affectedByKey(Constants.CHOOSE_TURN)
							&& !getCharacter().isLastPlayer()
							&& !playedAnAction;
		postponeTurnButton.setEnabled(!controlsLocked && canPostpone);
		cancelActionButton.setEnabled(getCharacter().affectedByKey(Constants.CANCEL_RECORDED_ACTION) && hasActionsLeft());
		
		boolean objectsNeedOpen = !getCharacter().getAllOpenableSites().isEmpty();
		openButton.setEnabled(objectsNeedOpen);
		
		landButton.setEnabled(getCharacter().canDoDaytimeRecord() && current!=null && current.isFlying() && !current.isBetweenTiles());
		landButton.setVisible(landButton.isEnabled());
		if (pickupItemButton!=null) {
			boolean canPickup = !landButton.isEnabled() && current!=null && current.isInClearing();
			pickupItemButton.setEnabled(canPickup);
			pickupItemButton.setVisible(canPickup);
		}
		if (dropInventoryButton!=null) {
			dropInventoryButton.setEnabled(current!=null && !current.isBetweenClearings() && !getCharacter().isBlocked());
		}
		abandonInventoryButton.setEnabled(current!=null && !current.isBetweenClearings() && !getCharacter().isBlocked());
		
		// Ditch Follower: only enabled during the pre-phase segment (phasing char has NeedsPrePhaseActivityDecision),
		// and only when the upcoming action is a Move, the guide is hidden, and there are followers who haven't
		// found hidden enemies. All three conditions must hold — ditching is meaningless for non-Move actions
		// (followers don't move) and irrelevant once the guide is visible or all followers are aware.
		String nextPendingAction = null;
		for (ActionRow ar : actionRows) {
			if (ar.isPending()) { nextPendingAction = ar.getAction(); break; }
		}
		boolean nextIsMove = nextPendingAction != null && nextPendingAction.startsWith("M");
		ditchFollowersButton.setEnabled(getCharacter().getNeedsPrePhaseActivityDecision() && nextIsMove && areActionFollowersToLeaveBehind);
		
		if (acm!=null) {
			acm.updateControls(phaseManager,!isFollowing,false);
		}
		getCharacterFrame().setCurrentPhaseManager(phaseManager);
		
		actionTable.repaint();
	}
	private void makeDefault(JButton button) {
		getCharacterFrame().getRootPane().setDefaultButton(button);
		button.grabFocus();
	}
	
	public void pressPlayNext() {
		playNextButton.doClick();
	}
	public void pressPlayAll() {
		playAllButton.doClick();
	}

	private void initComponents() {
		setSize(400, 400);
		setLayout(new BorderLayout());
		
		// Top
		top = new JPanel(new BorderLayout());
		JPanel panel = new JPanel(new GridLayout(1,4));
		playNextButton = new FlashingButton(PLAY_NEXT) {
			public void doWhenFlash() {
				SoundUtility.playClick();
			}
		};
		playNextButton.addActionListener(new ActionListener() {
			public void actionPerformed(ActionEvent ev) {
				if (/*!isAwaitingReactDecision() &&*/ !isAwaitingInterruptionDecision()) {
					playNext(false);
					getGameHandler().getInspector().redrawMap();
					updateControls();
				}
			}
		});
		panel.add(playNextButton);
		playAllButton = new JButton(PLAY_ALL);
		playAllButton.addActionListener(new ActionListener() {
			public void actionPerformed(ActionEvent ev) {
				playAll();
				getGameHandler().getInspector().redrawMap();
				updateControls();
			}
		});
		playAllButton.setEnabled(false);
		panel.add(playAllButton);
		JPanel specialButtons = new JPanel(new GridLayout(1,2));
		postponeTurnButton = new JButton("Postpone");
		postponeTurnButton.addActionListener(new ActionListener() {
			public void actionPerformed(ActionEvent ev) {
				getGameHandler().broadcast(getCharacter().getGameObject().getName(),"Postpones turn.");
				getCharacterFrame().hideYourTurn();
				getCharacter().setPlayOrder(-1); // set to -1 so that the RealmHostPanel will promote turn order properly
				getCharacter().setLastPlayer(false);
				getGameHandler().submitChanges();
			}
		});
		specialButtons.add(postponeTurnButton);
		cancelActionButton = new JButton("Cancel");
		cancelActionButton.addActionListener(new ActionListener() {
			public void actionPerformed(ActionEvent ev) {
				getGameHandler().broadcast(getCharacter().getGameObject().getName(),"Changes next action.");
				cancelAction();
			}
		});
		specialButtons.add(cancelActionButton);
		panel.add(specialButtons);
		DieRoller monsterDieRoller = game.getMonsterDie();
		monsterDieRoller.setAllRed();
		JLabel monsterDieLabel = new JLabel("Monster Die:",monsterDieRoller.getIcon(),SwingConstants.CENTER);
		monsterDieLabel.setHorizontalTextPosition(SwingConstants.LEFT);
		panel.add(monsterDieLabel);
		if (hostPrefs.usesSuperRealm()) {
			DieRoller nativeDieRoller = game.getNativeDie();
			nativeDieRoller.setAllWhite();
			JLabel nativeDieLabel = new JLabel("Native Die:",nativeDieRoller.getIcon(),SwingConstants.CENTER);
			nativeDieLabel.setHorizontalTextPosition(SwingConstants.LEFT);
			panel.add(nativeDieLabel);
		}
		top.add(panel,"Center");
		
		Box box = Box.createHorizontalBox();
		box.add(Box.createHorizontalGlue());
		blockWarningLabel = new JLabel();
		blockWarningLabel.setFont(new Font("Dialog",Font.BOLD,14));
		blockWarningLabel.setForeground(Color.red);
		box.add(Box.createHorizontalGlue());
		box.add(blockWarningLabel);
		top.add(box,"North");
		
		add(top,"North");
		
		// Table
		model = new ActionRowTableModel();
		actionTable = new JTable(model);
		actionTable.setDefaultRenderer(ImageIcon.class,new ActionIconRenderer());
		actionTable.setDefaultRenderer(JComponent.class,new ComponentRenderer());
		actionTable.getColumnModel().getColumn(1).setCellRenderer(new TextAreaTableCellRenderer());
		actionTable.setRowHeight(32);
		actionTable.getColumnModel().getColumn(0).setMaxWidth(45);
		actionTable.getColumnModel().getColumn(2).setMaxWidth(100);
		actionTable.getColumnModel().getColumn(2).setPreferredWidth(100);
		actionTable.getColumnModel().getColumn(3).setMaxWidth(45);
		add(new JScrollPane(actionTable),"Center");
		
		// Bottom
		boolean allowDropping = hostPrefs.hasPref(Constants.ADV_DROPPING);
		boolean allowPickup = allowDropping || hostPrefs.hasPref(Constants.OPT_THROWING_WEAPONS);
		//panel = new JPanel(new GridLayout(1,allowDropping?6:5));
		panel = new JPanel(new GridLayout(2,3));
		openButton = new JButton("Open");
		openButton.addActionListener(new ActionListener() {
			public void actionPerformed(ActionEvent ev) {
				openSite();
			}
		});
		panel.add(openButton);
		
		if (allowDropping) {
			dropInventoryButton = new JButton("Drop Item");
			dropInventoryButton.addActionListener(new ActionListener() {
				public void actionPerformed(ActionEvent ev) {
					doDrop(true);
				}
			});
			panel.add(dropInventoryButton);
		}
		else {
			panel.add(Box.createGlue());
		}

		JPanel swapPanel = new JPanel(new BorderLayout());
			if (allowPickup) {
				pickupItemButton = new JButton("Pickup Item");
				pickupItemButton.addActionListener(new ActionListener() {
					public void actionPerformed(ActionEvent ev) {
						doPickup();
					}
				});				
				swapPanel.add(pickupItemButton,"Center");
			}
		
			landButton = new JButton("Land Now");
			landButton.addActionListener(new ActionListener() {
				public void actionPerformed(ActionEvent ev) {
					if (getCharacter().land(getMainFrame())) {
						getGameHandler().getInspector().redrawMap();
						updateControls();
					}
				}
			});
			swapPanel.add(landButton,"East");
		panel.add(swapPanel);
		
		ditchFollowersButton = new JButton("Ditch Follower");
		ditchFollowersButton.addActionListener(new ActionListener() {
			public void actionPerformed(ActionEvent ev) {
				verifyAbandonActionFollowers();
				updateControls();
			}
		});
		panel.add(ditchFollowersButton);
		
		abandonInventoryButton = new JButton("Abandon Item");
		abandonInventoryButton.addActionListener(new ActionListener() {
			public void actionPerformed(ActionEvent ev) {
				doDrop(false);
			}
		});
		panel.add(abandonInventoryButton);
		
		finishedPlayButton = new FlashingButton("Done") {
			public void doWhenFlash() {
				SoundUtility.playClick();
			}
		};
		finishedPlayButton.addActionListener(new ActionListener() {
			public void actionPerformed(ActionEvent ev) {
				turnDone();
			}
		});
		panel.add(finishedPlayButton);
		add(panel, "South");
		
		updateControls();
	}
	private void doPickup() {
		TileLocation current = getCharacter().getCurrentLocation();
		String where = getCharacter().isHidden()?"at your feet":"in plain sight";
		if (current.isInClearing()) {
			ArrayList<RealmComponent> components = current.clearing.getClearingComponentsInPlainSight(getCharacter());
			ArrayList<RealmComponent> list = new ArrayList<RealmComponent>();
			for (RealmComponent item : components) {
				if (!item.getWeight().isMaximum()) {
					list.add(item);
				}
			}

			if (list.size()>0) {
				// Pickup an item (one at a time)
				StringBuffer sb = new StringBuffer();
				sb.append("Select item ");
				sb.append(where);
				sb.append(" to pick up:");
				RealmComponentOptionChooser chooser = new RealmComponentOptionChooser(getGameHandler().getMainFrame(),sb.toString(),true);
				chooser.addRealmComponents(list,false);
				chooser.setVisible(true);
				
				if (chooser.getSelectedText()!=null) {
					GameObject thing = chooser.getFirstSelectedComponent().getGameObject();
					thing.removeThisAttribute(Constants.PLAIN_SIGHT);
					thing.removeThisAttribute(Constants.DROPPED_BY);
					
					Loot.addItemToCharacter(getMainFrame(),getGameHandler().getUpdateFrameListener(),getCharacter(),thing,hostPrefs);
					getGameHandler().getUpdateFrameListener().stateChanged(new ChangeEvent(getCharacter()));
				}
			}
			else {
				JOptionPane.showMessageDialog(getMainFrame(),"There are no items "+where+" to pick up!","Pickup Item",JOptionPane.WARNING_MESSAGE);
			}
		}
		
		// If no other characters in the clearing, then you can pickup anything you want
		// If other characters, and you are unhidden, then they have a chance to block you EACH item!
	}
	private void doDrop(boolean plainSight) {
		TileLocation tl = getCharacter().getCurrentLocation();
		if (!tl.isBetweenClearings() && !tl.isBetweenTiles()) {
			String message = "Select Item to "+(plainSight?"Drop":"Abandon")+":";
			RealmTradeDialog chooser = new RealmTradeDialog(new JFrame(),message,false,true,true);
			chooser.setTradeObjects(getCharacter().getDroppableInventory());
			chooser.setVisible(true);
			
			RealmComponent rc = chooser.getFirstSelectedRealmComponent();
			
			if (rc!=null) {
				if (rc.isGoldSpecial()) {
					plainSight = false;
				}
				GameObject thing = rc.getGameObject();
				Inventory selInv = new Inventory(thing);
				if (selInv.canDeactivate()) {
					if (!TreasureUtility.doDeactivate(getMainFrame(),getCharacter(),selInv.getGameObject())) {
						return;
					}
				}
				
				TreasureUtility.doDrop(getCharacter(),thing,getGameHandler().getUpdateFrameListener(),plainSight);
				
				if (selInv.getRealmComponent().isGoldSpecial()) {
					GoldSpecialChitComponent gs = (GoldSpecialChitComponent)selInv.getRealmComponent();
					gs.expireEffect(getCharacter());
					getCharacter().addFailedGoldSpecial(gs);
					
					QuestRequirementParams qp = new QuestRequirementParams();
					qp.actionName = thing.getName();
					qp.actionType = CharacterActionType.AbandonMissionCampaign;
					qp.targetOfSearch = gs.getGameObject();
					if (getCharacter().testQuestRequirements(getMainFrame(),qp)) {
						getCharacterFrame().updateCharacter();
						getGameHandler().updateGlobalChat();
						getGameHandler().getInspector().redrawMap();
					}
				}
			}
		}
	}
	private boolean playNext(boolean fromPlayAll) {
		rollPendingActionsIntoView();
		ActionRow ar = nextAction();
		if (!getCharacter().isActive()) {
			ar.setCancelled(true);
			return true;
		}
		
		// Becomes unhidden at the start of the turn = before doing first action
		if (!getCharacter().hasDoneActionsToday() && !getCharacter().getGameObject().hasThisAttribute(Constants.NO_UNHIDE)) {
			getCharacter().setHidden(false);
			getCharacter().unhideAllCharacterFollowers();
		}
		
		ar.landCharacterIfNeeded();
		
		GameObject requiredObject = null; // Get this BEFORE doing the action, in case an item is sold during the action
		
		int afterRowIndex = currentActionRow+1;
		boolean pony = getCharacter().isPonyActive();
		if (!ar.isSpawned() && !ar.getIsFollowing()) { // don't do this test for followers!
			// Need to verify that action can actually occur
			TileLocation current = getCharacter().getCurrentLocation();
			boolean valid = getCharacter().actionIsValid(ar.getAction(),current);
			boolean isInCave = current.isInClearing() && current.clearing.isCave();
			boolean enlighted = current.isInClearing() && current.clearing.isLighted();
			boolean isOutside = !current.isInside(hostPrefs.hasPref(Constants.HOUSE2_RED_SPECIAL_SHELTER) || getCharacter().affectedByKey(Constants.ADVANCED_SHELTERS));
			boolean willBeOutside = false;
			if (ar.getAction().startsWith("M")) {
				TileLocation target = ar.getLocation();
				if ((!target.isInClearing() || !target.clearing.isCave()) && !target.clearing.holdsDwelling()) {
					willBeOutside = true;
				}
			}
			if (valid) {
				// It's valid, let's just make sure you aren't trying to use a sunlight phase in a cave, or bonus phases outside after using sheltered phases
				if (((isInCave&&!enlighted) || ar.willMoveToDarkCave()) && (phaseManager.hasUsedSunlight() || phaseManager.willRequireSunlight(ar.getAction()))) {
					if (fromPlayAll) {
						JOptionPane.showMessageDialog(this,"The next action ("+ar.getAction()+") is currently invalid.  Press \"Play Next\" to continue when you are ready.","Invalid Phase",JOptionPane.WARNING_MESSAGE);
						// Rather than make a BLANK phase automatically, return and let the player deal with the problem
						return false;
					}
						
					// Change into a BLANK phase
					ar.makeBlankPhase("No sunlight phases in caves!");
				}
				else if ((isOutside || willBeOutside) && phaseManager.hasUsedSheltered()) {
					if (fromPlayAll) {
						JOptionPane.showMessageDialog(this,"The next action ("+ar.getAction()+") is currently invalid.  Press \"Play Next\" to continue when you are ready.","Invalid Phase",JOptionPane.WARNING_MESSAGE);
						// Rather than make a BLANK phase automatically, return and let the player deal with the problem
						return false;
					}
						
					// Change into a BLANK phase
					ar.makeBlankPhase("No outdoor phases allowed after sheltered!");
				}
				else {
					if (phaseManager.canAddAction(ar.getAction(),pony,getGameHandler().getMainFrame())) {
						requiredObject = phaseManager.getNextRequiredObject(ar.getAction(),pony);
						int count = ar.getCount(); // The only time this will be >0 is when its a REST phase
						int allowed = phaseManager.getNumberOfActionsAllowed(ar.getAction(),pony);
						if (allowed>0 && (ar.willHavePostPhaseUpdates() || calendar.isFatiguePhasesType(month))) {
							allowed = 1;
						}
						if (allowed<count) {
							ar.setCount(allowed);
							ActionRow newAction = ar.makeCopy();
							newAction.setCount(count-allowed);
							actionRows.add(afterRowIndex,newAction); // add after this row
							model.fireTableDataChanged();
						}
					}
					else if (!current.isBetweenClearings()) {
						if (fromPlayAll) {
							JOptionPane.showMessageDialog(this,"The next action ("+ar.getAction()+") is currently invalid.  Press \"Play Next\" to continue when you are ready.","Invalid Phase",JOptionPane.WARNING_MESSAGE);
							// Rather than make a BLANK phase automatically, return and let the player deal with the problem
							return false;
						}
						
						// Change into an INVALID phase
						ar.makeInvalidPhase();
					}
				}
			}
			else {
				if (fromPlayAll) {
					JOptionPane.showMessageDialog(this,"The next action ("+ar.getAction()+") is currently invalid.  Press \"Play Next\" to continue when you are ready.","Invalid Phase",JOptionPane.WARNING_MESSAGE);
					// Rather than make a BLANK phase automatically, return and let the player deal with the problem
					return false;
				}
				// Change into a BLANK phase or INVALID
				ar.makeBlankPhase("Invalid phase!");
			}
		}
		
		TileLocation locationBeforeAction = getCharacter().getCurrentLocation();
		
		ar.process();
		
		if (fromPlayAll && ar.isCancelled() && ar.getActionId()==ActionId.Move) {
			// This undoes an invalid move action (sort of)
			ar.setResult("");
			ar.setCancelled(false);
			ar.setCompleted(false);
			JOptionPane.showMessageDialog(this,"The next action ("+ar.getAction()+") is currently invalid.  Press \"Play Next\" to continue when you are ready.","Invalid Phase",JOptionPane.WARNING_MESSAGE);
			return false;
		}
		
		TileLocation locationAfterAction = getCharacter().getCurrentLocation();
		if (ar.isCompleted() && calendar.hasSpecial(month)) {
			if (calendar.isFatiguePhasesOutside(month)) {
				if (!locationAfterAction.isInside(hostPrefs.hasPref(Constants.HOUSE2_RED_SPECIAL_SHELTER))) {
					if (locationBeforeAction.isInside(hostPrefs.hasPref(Constants.HOUSE2_RED_SPECIAL_SHELTER))) {
						getCharacter().setWeatherFatigue(ar.getCount()); //climbing a mountain costs two phases, but only after second phase the fatigue is triggered
					} else {
						getCharacter().setWeatherFatigue(ar.getPhaseCount()*ar.getCount());
					}
				}
			}
			if (calendar.isFatiguePhasesMountain(month)) {
				if (locationAfterAction.isInClearing() && locationAfterAction.clearing.isMountain()) {
					if (locationBeforeAction.isInClearing() && !locationBeforeAction.clearing.isMountain()) {
						getCharacter().setWeatherFatigue(ar.getCount()); //climbing a mountain costs two phases, but only after second phase the fatigue is triggered
					} else {
						getCharacter().setWeatherFatigue(ar.getPhaseCount()*ar.getCount());
					}
				}
			}
			if (calendar.isFatiguePhasesWater(month) && (ar.getAction().startsWith("M")||ar.getAction().startsWith("FLY"))) {
				if (locationAfterAction.isInClearing() && locationAfterAction.clearing.isWater() && !locationAfterAction.clearing.isFrozenWater() && !getCharacter().affectedByKey(Constants.SEAFARING)) {
					if (!locationAfterAction.isInside(hostPrefs.hasPref(Constants.HOUSE2_RED_SPECIAL_SHELTER))) {
						getCharacter().setWeatherFatigue(ar.getCount());
					}
				}
			}
			
			getCharacterFrame().fatigueToContinue();
		}
		
		//CJM -- This would be where to check if you ended in a cave or not
		if(locationAfterAction != null && (locationAfterAction.clearing == null || !locationAfterAction.isCave())){
			endConditionalPermanentSpells("ends_in_sunlight");
		}
		
		//CJM -- check to see if the character failed a hide while Blend Into Background X is active
		if(ar.getActionId() == ActionId.Hide && !getCharacter().isHidden()){
			endConditionalPermanentSpells(Constants.BLENDING);
		}
		
		//CJM -- did you search and find something awesome?
		if(ar.getActionId() == ActionId.Search && SearchWasFruitful(ar.getResult())){
			endConditionalPermanentSpells("seeking");
		}
		
		updateNextPendingAction();
		// updateNextPendingAction() scans actionRows for the next pending entry. If the action that
		// just ran was a multi-phase split (splitMultiPhaseAction()), its continuation row hasn't been
		// inserted into actionRows yet, so the scan falls through to the action AFTER the continuation
		// (e.g. Hide) and sets a stale NEXT_PENDING_ACTION. Override it now with the continuation's
		// action so that submitChanges() sends the correct value — the pre-phase dialog header on
		// all clients reads this attribute to show the action icon for the coming phase.
		ActionRow pendingContinuation = ar.getNewAction();
		if (pendingContinuation != null && pendingContinuation.isContinuation()) {
			getCharacter().setNextPendingAction(pendingContinuation.getAction());
		}
		getCharacterFrame().updateCharacter(); // added this 7/15/2005 - will this be too CPU intensive?
		
		
		//CJM -- Just marking where the current code tests quest requirements
		QuestRequirementParams params = new QuestRequirementParams();
		params.timeOfCall = GamePhaseType.EndOfPhase;

		if (getCharacter().testQuestRequirements(getMainFrame(),params)) {
			getCharacterFrame().updateCharacter();
			getGameHandler().getInspector().redrawMap();
		}
		
		getGameHandler().updateGlobalChat();
		getGameHandler().submitChanges(); // Will this work okay?
		
		actionTable.repaint();
		if (!ar.isPending()) {
			// Detach any action followers who stopped following during this phase's pre-phase window.
			// Their release-batch markers (guideId + phase) were already stamped at decision time in
			// CharacterFrame.submitPrePhaseActivities()/cascadeStopFollowing() — suppress
			// removeActionFollower()'s own internal per-follower summon check (pass null dice) since
			// ActionRow.processReleasedFollowerBatch() performs ONE shared summon check for the whole batch.
			// Defensive guard: if any follower has setStopFollowing(true) set but no batch stamp,
			// stamp them now so processReleasedFollowerBatch() can complete their turn. In normal
			// flow every stop-following path calls markReleasedFromGuide() before this point; this
			// catch-all handles any edge case that slips through.
			for (CharacterWrapper follower:getCharacter().getStoppedActionFollowers()) {
				DebugUtility.diag("[IPD] playNext detaching stopped follower " + follower.getGameObject().getName()
					+ " batchGuideId=" + follower.getReleaseBatchGuideId()
					+ " batchPhase=" + follower.getJustReleasedFollowerActionCount());
				if (follower.getReleaseBatchGuideId() == null) {
					int stamp = getCharacter().getNumberOfPerformedActionPhasesToday();
					DebugUtility.diag("[IPD] playNext defensive stamp: follower=" + follower.getGameObject().getName()
						+ " missing batch stamp, stamping now stamp=" + stamp
						+ " guide=" + getCharacter().getGameObject().getName());
					follower.markReleasedFromGuide(getCharacter(), stamp);
				}
				getCharacter().removeActionFollower(follower,null,null);
			}
		
			// Collect any newActions that may have spawned (ie., Curse as the result of a search).
			// Continuation rows (split multi-phase actions) are NOT marked spawned and do NOT get an
			// immediate logAction() — they process normally as independent phases on the next playNext().
			ArrayList<ActionRow> newActions = new ArrayList<>();
			ActionRow newAction = ar.getNewAction();
			while(newAction!=null) {
				if (!newAction.isContinuation()) {
					newAction.setSpawned(true);
					newAction.logAction(); // new actions wont have been processed directly, so need a log (I think)
				}
				newActions.add(newAction);
				newAction = newAction.getNewAction();
			}
			if (!newActions.isEmpty()) {
				actionRows.addAll(afterRowIndex,newActions); // add after this row
				model.fireTableDataChanged();
			}
			
			// Energize any permanent spells
			ArrayList<String> se = getCharacter().getSpellExtras();
			int seBefore = se==null?0:se.size();
			spellMaster.energizePermanentSpells(getGameHandler().getMainFrame(),game);
			ar.updateBlocked(hostPrefs); // check block status AFTER energizing spells - BUG 1624
			getCharacterFrame().updateControls();
			se = getCharacter().getSpellExtras();
			int seAfter = se==null?0:se.size();
			if (seAfter>seBefore) {
				// A spell (or spells) were energized automatically during the turn.  Make sure these
				// make it into the PhaseManager
				ArrayList<GameObject> ses = getCharacter().getSpellExtraSources();
				for (int i=seBefore;i<seAfter;i++) {
					String seAction = se.get(i);
					GameObject seGo = ses.get(i);
					phaseManager.addFreeAction(seAction,seGo);
				}
			}
			
			TileLocation loc = getCharacter().getCurrentLocation();
			if (loc!=null) {
				getCharacter().getCurrentLocation().energizeItems();
			}
			
			// Make sure action gets added to the phase manager
			if (acm==null || !ar.isCancelled()) { // don't add canceled phases when using timeless jewel
				if (ar.isBlankPhase()) {
					phaseManager.addPerformedPhase(ar.getAction(),(GameObject)null,pony,locationAfterAction);
				}
				else {
					// Separate phases in case there is a mountain move or rest block
					String phase = ar.getAction();
					if (phase!=null) {
						ArrayList<String> separatePhases = new ArrayList<>();
						for (int i=0;i<ar.getCount();i++) {
							if (phase.indexOf(",")>=0) {
								StringTokenizer phases = new StringTokenizer(phase,",");
								while(phases.hasMoreTokens()) {
									separatePhases.add(phases.nextToken());
								}
							}
							else {
								separatePhases.add(phase);
							}
						}
						
						int ponyMovesBefore = phaseManager.getPonyMoves();
						for (String aPhase : separatePhases) {
							phaseManager.addPerformedPhase(aPhase,requiredObject,pony,locationAfterAction);
							
							// refresh the required object, so that freeActions isn't used more than is available!
							requiredObject = phaseManager.getNextRequiredObject(ar.getAction(),pony);
							updatePhaseManagerCurrentLocation();
						}
						int ponyMovesAfter = phaseManager.getPonyMoves();
						
						if (ponyMovesBefore>ponyMovesAfter) {
							// PCT-Flow: step 6.iv-vi (Batch-NLF-In) — the Pony-extra-move case named
							// explicitly in the spec. See Phasing_Character_Turn_Flow.txt.
							// Need to "ditch" all pony-less followers
							for (CharacterWrapper follower : getCharacter().getActionFollowers()) {
								BattleHorse horse = follower.getActiveSteed();
								if (horse==null || horse.isDead() || !horse.doublesMove()) {
									ClearingUtility.moveToLocation(follower.getGameObject(), locationBeforeAction);
									// Runs after ar.process() returned for this phase (addActionPhasePerformedToday()
									// already incremented), so no +1 adjustment — same timing as releaseLastPhaseFollowers().
									follower.markReleasedFromGuide(getCharacter(), getCharacter().getNumberOfPerformedActionPhasesToday());
									getCharacter().removeActionFollower(follower, null, null);
									getGameHandler().broadcast(follower.getGameObject().getName(),"Unable to follow Guide:  Guide is on a Pony");
								}
							}
							for (RealmComponent hireling : getCharacter().getFollowingHirelings()) {
								BattleHorse horse = hireling.getHorse(false); // don't check location here!  If guide can do it, so can natives
								if (horse==null || horse.isDead() || !horse.doublesMove()) {
									// moving to the clearing is sufficient here
									ClearingUtility.moveToLocation(hireling.getGameObject(), locationBeforeAction);
									getGameHandler().broadcast(hireling.getGameObject().getName(),"Unable to follow Guide:  Guide is on a Pony");
								}
							}
						}
						
						if (spellMaster.expirePhaseSpells()) {
							getCharacterFrame().updateCharacter();
						}
						getCharacter().expireTemporaryPotions();
						getCharacter().endActivePhaseChits();
					}
				}
			}
			
			return true;
		}
		return false;
	}
	
	private static boolean SearchWasFruitful(String result) {
		//CJM -- this is very rough. I will have to test and make sure I catch all the possible results I need.
		if(result.contains("Nothing")) return false;
		if(result.contains("none")) return false;
		
		if(result.contains("Found")) return true;
		if(result.contains("Discover")) return true;
		
		return false;
	}
	
	private void playAll() {
		while(nextAction()!=null && !isAwaitingFollowersWeatherFatigue() && !isAwaitingInterruptionDecision()) {
			if (!playNext(true)) {
				// player cancelled action, or awaiting input (like transport to caves result in TableLoot)
				break;
			}
		}
	}
	
	public boolean hasActionsLeft() {
		return (getCharacter().canDoDaytimeRecord() && phaseManager.hasActionsLeft()) || isNextAction();
	}
	private boolean isNextAction() {
		for (ActionRow ar:actionRows) {
			if (ar.isPending()) {
				return true;
			}
		}
		return false;
	}
	private ActionRow nextAction() {
		int n=0;
		for (ActionRow ar:actionRows) {
			if (ar.isPending()) {
				currentActionRow = n;
				return ar;
			}
			n++;
		}
		return null;
	}
	
	private void openSite() {
		Collection<GameObject> openable = getCharacter().getAllOpenableSites();
		if (TreasureUtility.openOneObject(getGameHandler().getMainFrame(),getCharacter(),openable,getGameHandler().getUpdateFrameListener(),false)!=null) {
			updateControls();
		}
	}
	
	private Collection<RealmComponent> getUnavailableManeuverOptions() {
		// Limit maneuver choices to those that can handle the heaviest piece of inventory
		Strength heaviestInventory = getCharacter().getNeededSupportWeight();
		ArrayList<RealmComponent> list = new ArrayList<>();
		for (CharacterActionChitComponent chit : getCharacter().getActiveMoveChits()) {
			if (!chit.getStrength().strongerOrEqualTo(heaviestInventory)) {
				list.add(chit);
			}
		}
		// Add any boots cards or horses
		for (GameObject go : getCharacter().getActiveInventory()) {
			RealmComponent rc = RealmComponent.getRealmComponent(go);
			if (go.hasThisAttribute("boots")) {
				Strength bootStrength = RealmUtility.getBootsStrength(go);
				if (!bootStrength.strongerOrEqualTo(heaviestInventory)) {
					list.add(rc);
				}
			}
			else if (rc.isHorse()) {
				// Check strength on trot side only (usually stronger than gallop)
				Strength trotStrength = new Strength(go.getAttribute("trot","strength"));
				if (!trotStrength.strongerOrEqualTo(heaviestInventory)) {
					list.add(rc);
				}
			}
		}
		return list;
	}
	
	private void turnDone() {
		turnDone(true);
	}
	// PCT-Flow: steps 13-14 — the PC's own final Done click and EOCTMS (includeSummonCheck=true path).
	// The includeSummonCheck=false path is instead Batch-NLF-1/End's own per-character Done bookkeeping,
	// called from ActionRow.completeFollowerTurnDataOnly() rather than through here. See
	// Phasing_Character_Turn_Flow.txt.
	// includeSummonCheck: false when this character's turn is being force-completed as part of a
	// released-follower batch (ActionRow.processReleasedFollowerBatch()) — the batch processor performs
	// a single shared monster-summoning check for the whole batch instead of one per character.
	void turnDone(boolean includeSummonCheck) {
		// TEMP-EOCTMS-DEBUG: unconditional entry trace (the later gate on getsTurn/current/isMinion/
		// isSleep silently skips the chit-flip+summon block and its own logging below, so without this
		// there's no visible evidence turnDone() was entered at all when that gate is false).
		DebugUtility.diag("[IPD] turnDone ENTRY char=" + getCharacter().getGameObject().getName()
			+ " includeSummonCheck=" + includeSummonCheck
			+ " getsTurn=" + getsTurn
			+ " current=" + getCharacter().getCurrentLocation()
			+ " isMinion=" + getCharacter().isMinion()
			+ " isSleep=" + getCharacter().isSleep()
			+ " playOrder=" + getCharacter().getPlayOrder()
			+ " isPlayingTurn=" + getCharacter().isPlayingTurn());
		// Assign combat order here
		getCharacter().setCombatPlayOrder(game.getNextDayTurnCount());
		
		// Check to see if any chits are going to be hindered in combat due to inventory, and report it here
		Collection<RealmComponent> c = getUnavailableManeuverOptions();
		if (getGameHandler().isOption(RealmSpeakOptions.HEAVY_INV_WARNING) && c.size()>0) {
			RealmComponentDisplayDialog dialog = new RealmComponentDisplayDialog(
					getGameHandler().getMainFrame(),
					"Warning!",
					"The following options will be unavailable for combat due to heavy inventory:");
			dialog.addRealmComponents(c);
			dialog.setVisible(true);
		}
		
		getGameHandler().broadcast(getCharacter().getGameObject().getName(),"Ends turn: "+getCharacter().getCurrentLocation());
		
		// If the getCharacter() was blocked, be sure to note this in the action list
		if (actionRows.size()>0) {
			// NOTE:  current action type codes will be off, but I don't think it matters anymore...
			// Actually, it does, so keep these up to date
			Collection<String> atc = getCharacter().getCurrentActionTypeCodes();
			Collection<String> oldCodes = new ArrayList<>();
			if (atc!=null) {
				oldCodes.addAll(atc);
			}
			
			// First, blow away current actions...
			getCharacter().clearCurrentActions();

			// Now, rebuild them from actionRows
			boolean blocked = false;
			Iterator<String> fi = oldCodes.iterator();
			for (ActionRow ar:actionRows) {
				if (!blocked && ar.isCancelled()) {
					blocked = true;
					getCharacter().addCurrentAction(Constants.BLOCKED);
					getCharacter().addCurrentActionValid(false);
					getCharacter().addCurrentActionTypeCode("XX");
				}
				String action = ar.getAction();
				if (action!=null) { // might be null if there was a re-roll on a table
					// oldCodes may have fewer entries than actionRows when continuation rows from
					// multi-phase splits are present — fall back to "*" if exhausted.
					String actionTypeCode = fi.hasNext() ? fi.next() : "*";
					for (int n=0;n<ar.getCount();n++) {
						if (ar.isBlankPhase()) {
							getCharacter().addCurrentAction("("+action+")");
							getCharacter().addCurrentActionValid(false);
						}
						else {
							getCharacter().addCurrentAction(action);
							getCharacter().addCurrentActionValid(true);
						}
						getCharacter().addCurrentActionTypeCode(actionTypeCode);
					}
				}
			}
		}
		
		// play turn is over
		getCharacter().resetClearingPlot(); // all moved, so clear this out
		
		// If the getCharacter() was flying, make sure he/she has landed!
		getCharacter().land(getGameHandler().getMainFrame());
		TileLocation current = getCharacter().getCurrentLocation();
		
		if (current!=null) {
			getCharacter().getCurrentLocation().energizeItems();
		}
		getCharacter().expireTemporaryPotions();
		
		//CJM -- Quest check here
		// Test requirements (in case any are dependent on end of turn)
		QuestRequirementParams params = new QuestRequirementParams();
		params.timeOfCall = GamePhaseType.EndOfTurn;
		if (getCharacter().testQuestRequirements(getMainFrame(),params)) {
			getCharacterFrame().updateCharacter();
			getGameHandler().getInspector().redrawMap();
		}
		getGameHandler().updateGlobalChat();
		
		// Flip chits, and summon monsters/natives
		if (getsTurn && current!=null && !getCharacter().isMinion() && !getCharacter().isSleep()) {
			// UPDATE - According to RH, it doesn't matter whether or not you completed actions: if you fall asleep, you simply aren't there until Sunset
			if (current!=null && current.clearing!=null) {
				for (RealmComponent chit : current.clearing.getClearingComponents()) {
					if (chit.isGoldSpecial()) {
						((GoldSpecialChitComponent)chit).drawFrontside();
					}
				}
			}
			if (hostPrefs.hasPref(Constants.SR_REVEAL_TRAVELERS)) {
				if (current!=null && current.tile!=null) {
					for (ClearingDetail cl : current.tile.getClearings()) {
						for (RealmComponent chit : cl.getClearingComponents()) {
							if (chit.isGoldSpecial()) {
								((GoldSpecialChitComponent)chit).drawFrontside();
							}
						}
					}
				}
			}
			
			if (!getCharacter().isHidden() || !hostPrefs.hasPref(Constants.OPT_QUIET_MONSTERS)) {
				ArrayList<StateChitComponent> flipped = current.tile.setChitsFaceUp();
				for(StateChitComponent chit:flipped) {
					getGameHandler().broadcast(getCharacter().getGameObject().getName(),"Reveals: "+chit.getGameObject().getName());
				}
			}
			DebugUtility.diag("[IPD] turnDone char=" + getCharacter().getGameObject().getName()
				+ " includeSummonCheck=" + includeSummonCheck);
			if (includeSummonCheck) {
				DieRoller monsterDieRoller = game.getMonsterDie();
				DieRoller nativeDieRoller = game.getNativeDie();
				ArrayList<GameObject> summoned = new ArrayList<>();
				boolean isFollowerChar = getCharacter().getCharacterImFollowing()!=null;
				boolean summonGatePassed = !hostPrefs.hasPref(Constants.SR_NO_SUMMONING_FOR_FOLLOWERS) || !isFollowerChar || getCharacter().isStopFollowing();
				if (summonGatePassed) {
					SetupCardUtility.summonMonsters(hostPrefs,summoned,getCharacter(),monsterDieRoller,nativeDieRoller);
				}

				// TEMP-EOCTMS-DEBUG: diagnostic trace for observing monster-summoning order/timing.
				// Both the [IPD] line and the modal dialog are gated on the "Enable Diagnostics"
				// host option (DebugUtility.DIAGNOSTICS).
				// Remove once this testing pass is complete — grep TEMP-EOCTMS-DEBUG to find all pieces.
				StringBuilder eoctms = new StringBuilder();
				eoctms.append("Character: ").append(getCharacter().getGameObject().getName()).append("\n");
				eoctms.append("Location: ").append(current).append("\n");
				eoctms.append("Monster die: ").append(monsterDieRoller.getValue(0)).append("\n");
				eoctms.append("Native die: ").append(nativeDieRoller!=null ? String.valueOf(nativeDieRoller.getValue(0)) : "(n/a)").append("\n");
				eoctms.append("Is follower: ").append(isFollowerChar).append("\n");
				eoctms.append("SR_NO_SUMMONING_FOR_FOLLOWERS: ").append(hostPrefs.hasPref(Constants.SR_NO_SUMMONING_FOR_FOLLOWERS)).append("\n");
				eoctms.append("isStopFollowing: ").append(getCharacter().isStopFollowing()).append("\n");
				eoctms.append("Summon check ran: ").append(summonGatePassed).append("\n");
				eoctms.append("Summoned: ").append(summoned.isEmpty() ? "(none)" : summoned.stream().map(GameObject::getName).collect(java.util.stream.Collectors.joining(", ")));
				DebugUtility.diag("[IPD] turnDone EOCTMS " + eoctms.toString().replace("\n", " | "));
				if (DebugUtility.isDiagnostics()) {
					JOptionPane.showMessageDialog(getGameHandler().getMainFrame(), eoctms.toString(), "EOCTMS Diagnostic", JOptionPane.INFORMATION_MESSAGE);
				}

				if (getGameHandler().isOption(RealmSpeakOptions.TURN_END_RESULTS)) {
					if (!summoned.isEmpty()) {
						RealmObjectPanel panel = new RealmObjectPanel();
						panel.addObjects(summoned);
						JScrollPane sp = new JScrollPane(panel);
						ComponentTools.lockComponentSize(sp,400,300);
						JOptionPane.showMessageDialog(getGameHandler().getMainFrame(),sp,"Summoned this turn",JOptionPane.PLAIN_MESSAGE,null);
					}
				}
			} else {
				DebugUtility.diag("[IPD] turnDone char=" + getCharacter().getGameObject().getName()
					+ " -> SKIP summon check (batch-released; shared batch summon handles this)");
			}

			ArrayList<GameObject> list = getCharacter().getAllActiveInventoryThisKeyAndValue(Constants.DWELLING_GOLD,null);
			if (!list.isEmpty()) {
				GameObject dwelling = ClearingUtility.findDwellingInClearing(getCharacter().getCurrentLocation());
				if (dwelling!=null) {
					for (GameObject go:list) {
						String roll = go.getThisAttribute(Constants.DWELLING_GOLD);
						int gain = RandomNumber.getFromDieString(roll);
						getCharacter().addGold(gain);
						getGameHandler().broadcast(
								getCharacter().getGameObject().getName(),
								"The "+go.getName()+" acquired "+gain+" gold for the "+getCharacter().getName()+" at the "+dwelling.getName());
					}
				}
			}
			checkGuildTrainingBonus(current);
			checkGuildDayEndServices(current);
			checkGuildHiddenAtEvening(current);
		}

		// PCT-Flow: step 15 — release any remaining followers now that step 14 (the PC's own EOCTMS,
		// above) is done. Deliberately outside the getsTurn-gated block above: the guide's day ends
		// (and followers must be freed) even if the guide themselves was asleep/blocked/a minion and so
		// never got their own summon check. Placed here (not in updateControls()'s polling loop) so
		// this waits for the PC's actual Done click instead of firing the moment actionsLeft goes false,
		// which could be well before the human clicks anything. See Phasing_Character_Turn_Flow.txt.
		// Flush any still-pending per-phase batch BEFORE the day's-end release stamps its own, so the
		// two keep their separate EOCTMS events (steps 10.a and 15.b). releaseLastPhaseFollowers()
		// stamps with the UNADJUSTED final phase count, which is the same number an in-phase drop from
		// that same final phase carries - so a batch that was missed earlier would otherwise be bucketed
		// together with the day's-end batch and collapse two events into one. Normally a no-op: the
		// per-phase batch was already consumed when its own phase's post-phase settled.
		ActionRow.processReleasedFollowerBatch(getCharacter(), getGameHandler(), "Batch-NLF-1");
		if (currentActionRow >= 0 && currentActionRow < actionRows.size()) {
			actionRows.get(currentActionRow).releaseLastPhaseFollowers();
		} else {
			// Guide finished with no action rows (empty day — blocked, sleeping, or no actions recorded).
			// releaseLastPhaseFollowers() is an ActionRow instance method and cannot be called here, so
			// replicate its release logic directly: stamp and remove every follower so the Batch-NLF-End
			// call below can process them. Without this, followers are never stamped and their turns freeze.
			int phasesNow = getCharacter().getNumberOfPerformedActionPhasesToday();
			DebugUtility.diag("[IPD] turnDone no-action-rows fallback: releasing followers of "
				+ getCharacter().getGameObject().getName() + " phase=" + phasesNow);
			for (CharacterWrapper follower : getCharacter().getActionFollowers()) {
				follower.markReleasedFromGuide(getCharacter(), phasesNow);
				getCharacter().removeActionFollower(follower, null, null);
			}
		}
		ActionRow.processReleasedFollowerBatch(getCharacter(), getGameHandler(), "Batch-NLF-End");

		// Test requirements one more time (in case any are dependent on start of evening)
		params.timeOfCall = GamePhaseType.StartOfEvening; // technically not evening until all players are done with their turn, but this is good enough I think
		if(getCharacter().testQuestRequirements(getMainFrame(),params)) {
			getGameHandler().getInspector().redrawMap();
		}
		
		getCharacter().distributeMonsterControlInCurrentClearing();
		
		// cleanup and notify host
		getCharacterFrame().hideYourTurn();
		DebugUtility.diag("[IPD] OFFICIAL TURN END char=" + getCharacter().getGameObject().getName()
			+ " via turnDone(includeSummonCheck=" + includeSummonCheck + ")");
		getCharacter().setPlayOrder(0);
		getCharacter().setLastPlayer(false);
		getCharacter().setLastPreemptivePlayer(false);
		getGameHandler().submitChanges();
	}
	
	private void checkGuildDayEndServices(TileLocation current) {
		CharacterWrapper character = getCharacter();
		String guildName = character.getCurrentGuild();
		if (guildName == null || current == null || current.clearing == null) return;
		for (RealmComponent rc : current.clearing.getClearingComponents()) {
			if (rc.isGuild() && guildName.equals(rc.getGameObject().getThisAttribute(Constants.GUILD))) {
				GuildStore guildStore = character.getCurrentGuildStore(false);
				if (guildStore != null) {
					String result = guildStore.doGuildDayEndService(getMainFrame(), character);
					if (result != null) {
						getGameHandler().broadcast(character.getGameObject().getName(), result);
					}
				}
				break;
			}
		}
	}
	private void checkGuildHiddenAtEvening(TileLocation current) {
		CharacterWrapper character = getCharacter();
		String guildName = character.getCurrentGuild();
		if (guildName == null || current == null || current.clearing == null) return;
		if (character.isHidden()) return;
		for (RealmComponent rc : current.clearing.getClearingComponents()) {
			if (rc.isGuild() && guildName.equals(rc.getGameObject().getThisAttribute(Constants.GUILD))) {
				if (GuildOperationsManager.gainsHiddenAtGuild(character)) {
					character.setHidden(true);
					getGameHandler().broadcast(character.getGameObject().getName(),
						character.getName() + " is hidden at the " + rc.getGameObject().getName() + " (guild membership).");
					System.out.println("[GUILD_TEST:HIDDEN-01] "+character.getGameObject().getName()+" is now hidden at their guild (level "+character.getCurrentGuildLevel()+")");
				}
				break;
			}
		}
	}
	private void checkGuildTrainingBonus(TileLocation current) {
		CharacterWrapper character = getCharacter();
		String guildName = character.getCurrentGuild(false); // include pledge holders (Level 0)
		if (guildName == null || current == null || current.clearing == null) return;
		// Training requires a full idle day (no actions recorded).
		if (character.hasDoneActionsToday()) return;
		for (RealmComponent rc : current.clearing.getClearingComponents()) {
			if (!rc.isGuild() || !guildName.equals(rc.getGameObject().getThisAttribute(Constants.GUILD))) continue;
			GuildStore guildStore = character.getCurrentGuildStore(false);
			if (guildStore == null) break;

			ArrayList<String[]> available = guildStore.getAvailableTrainings(character);
			String activeKey = character.getGameObject().getThisAttribute(Constants.GUILD_ACTIVE_TRAINING);
			String _idleStr = character.getGameObject().getThisAttribute(Constants.GUILD_TRAINING_IDLE_DAYS);
			int idleDays = (_idleStr != null && !_idleStr.isEmpty()) ? Integer.parseInt(_idleStr) : 0;

			// Nothing to train and nothing in progress — skip
			if (available.isEmpty() && activeKey == null) break;

			// Build option labels; in-progress training shows day count
			ArrayList<String> optionLabels = new ArrayList<>();
			for (String[] opt : available) {
				String key = opt[0];
				String label = opt[1];
				if (key.equals(activeKey)) {
					int nextDay = idleDays + 1;
					label = label + " (Day " + nextDay + " of 2" + (nextDay >= 2 ? " — Complete" : "") + ")";
				}
				optionLabels.add(label);
			}
			optionLabels.add("None");

			String[] options = optionLabels.toArray(new String[0]);
			final int[] choiceHolder = {-1};
			javax.swing.JDialog trainingDialog = new javax.swing.JDialog((java.awt.Frame)getMainFrame(), guildName + " Training", true);
			javax.swing.JPanel btnPanel = new javax.swing.JPanel(new java.awt.GridLayout(options.length, 1, 0, 4));
			for (int bi = 0; bi < options.length; bi++) {
				final int bIdx = bi;
				javax.swing.JButton btn = new javax.swing.JButton(options[bi]);
				boolean isLastButton = (bi == options.length - 1); // "None" button
				boolean disabled = !isLastButton && bi < available.size()
						&& available.get(bi).length > 2 && "disabled".equals(available.get(bi)[2]);
				if (disabled) {
					btn.setEnabled(false);
				} else {
					btn.addActionListener(ae -> { choiceHolder[0] = bIdx; trainingDialog.dispose(); });
				}
				btnPanel.add(btn);
			}
			javax.swing.JPanel trainingContent = new javax.swing.JPanel(new java.awt.BorderLayout(0, 10));
			trainingContent.setBorder(javax.swing.BorderFactory.createEmptyBorder(12, 15, 12, 15));
			trainingContent.add(new javax.swing.JLabel("<html>" + character.getName() + " is at the " + guildName + " with no actions.<br>Choose a TRAINING to pursue today:</html>"), java.awt.BorderLayout.NORTH);
			trainingContent.add(btnPanel, java.awt.BorderLayout.CENTER);
			trainingDialog.setContentPane(trainingContent);
			trainingDialog.pack();
			trainingDialog.setLocationRelativeTo(getMainFrame());
			trainingDialog.setVisible(true);
			int choice = choiceHolder[0];

			// None (last button) or dialog closed
			if (choice < 0 || choice == options.length - 1) break;

			String chosenKey = available.get(choice)[0];

			// If switching to a different training, reset the counter
			if (!chosenKey.equals(activeKey)) {
				idleDays = 0;
				character.getGameObject().setThisAttribute(Constants.GUILD_ACTIVE_TRAINING, chosenKey);
			}

			// Auto-hide on each training day (unless already blocked/hidden)
			if (!character.isBlocked() && !character.isHidden()) {
				character.setHidden(true);
				getGameHandler().broadcast(character.getGameObject().getName(),
					character.getName() + " is hidden while training at the " + guildName + ".");
				System.out.println("[GUILD_TEST:TRAIN-HIDE-01] "+character.getGameObject().getName()+" hidden on training day");
			}

			idleDays++;
			character.getGameObject().setThisAttribute(Constants.GUILD_TRAINING_IDLE_DAYS, String.valueOf(idleDays));

			if (idleDays >= 2) {
				// Training complete
				character.getGameObject().removeThisAttribute(Constants.GUILD_ACTIVE_TRAINING);
				character.getGameObject().setThisAttribute(Constants.GUILD_TRAINING_IDLE_DAYS, "0");
				if (Constants.GUILD_TRAINING_PLEDGE.equals(chosenKey)) {
					int expiryDay = game.getDay() + 15; // 14 usable days; expires BIRDSONG of day+15
					character.getGameObject().setThisAttribute(Constants.GUILD_TRAINING_EXPIRES, String.valueOf(expiryDay));
					guildStore.applyGuildTrainingBonus(getMainFrame(), character);
					getGameHandler().broadcast(character.getGameObject().getName(),
						"Completes pledge training at the " + guildName + "; bonus expires on day " + expiryDay + ".");
					System.out.println("[GUILD_TEST:TRAIN-COMPLETE-01] "+character.getGameObject().getName()+" pledge training complete, expires day "+expiryDay);
				} else {
					String result = guildStore.applyServiceTraining(getMainFrame(), character, chosenKey);
					String msg = (result != null) ? result : ("Completes " + chosenKey + " training at the " + guildName + ".");
					getGameHandler().broadcast(character.getGameObject().getName(), msg);
					System.out.println("[GUILD_TEST:TRAIN-COMPLETE-02] "+character.getGameObject().getName()+" service training complete: "+chosenKey);
				}
			} else {
				getGameHandler().broadcast(character.getGameObject().getName(),
					"Trains at the " + guildName + ": " + available.get(choice)[1] + " (day " + idleDays + " of 2).");
			}
			break;
		}
	}
	private class ActionIconRenderer extends DefaultTableCellRenderer {
		public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
			setHorizontalAlignment(SwingConstants.CENTER);
			setIcon((ImageIcon)value);
			setText("");
			return this;
		}
	}
	
	private class ComponentRenderer extends DefaultTableCellRenderer {
		public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus, int row, int column) {
			if (value!=null && value instanceof JComponent) {
				return (JComponent)value;
			}
			setText("");
			setIcon(null);
			return this;
		}
	}

	private static final String[] ACTION_ROW_HEADER = { "Action", "Description","Dice", "Done" };
	private static final Class[] ACTION_ROW_CLASS = { ImageIcon.class, String.class, JComponent.class,ImageIcon.class };

	private class ActionRowTableModel extends AbstractTableModel {
		public ActionRowTableModel() {
		}

		public int getColumnCount() {
			return ACTION_ROW_HEADER.length;
		}

		public String getColumnName(int index) {
			return ACTION_ROW_HEADER[index];
		}

		public Class getColumnClass(int index) {
			return ACTION_ROW_CLASS[index];
		}

		public int getRowCount() {
			return actionRows.size();
		}

		public Object getValueAt(int row, int col) {
			if (row < actionRows.size()) {
				ActionRow ar = actionRows.get(row);
				switch (col) {
					case 0:
						return ar.getIcon();
					case 1:
						return ar.getDescription();
					case 2:
						return ar.getRoller();
					case 3:
						return ar.getStatusIcon();
				}
			}
			return null;
		}
	}
	// verifyAbandonActionFollowers() is called by the Ditch Follower button. The old "Unwanted Followers?"
	// confirm dialog has been removed — the guide's click on the button is already a deliberate action.
	// When a hidden guide has unaware followers, the pre-phase activity system fires (via the
	// hiddenGuideWithUnawareFollowers trigger in ActionRow) and the "Done: Pre-Phase" button appears.
	// The guide uses the existing Ditch Follower button to invoke doAbandonActionFollowers() and drop
	// whichever followers they choose, then clicks "Done: Pre-Phase" to proceed. No modal dialog needed.
	public void verifyAbandonActionFollowers() {
		doAbandonActionFollowers();
		updateControls();
	}
	// PCT-Flow: step 2.i.a — guide ditches follower(s) during PC's own phase-start activities, forming
	// Batch-NLF-PC-Pre. See Phasing_Character_Turn_Flow.txt.
	public void doAbandonActionFollowers() {
		TileLocation guideLoc = getCharacter().getCurrentLocation();
		ArrayList<CharacterWrapper> inClearingFollowers = new ArrayList<>();
		for (CharacterWrapper aFollower : actionFollowers) {
			TileLocation followerLoc = aFollower.getCurrentLocation();
			if (guideLoc != null && guideLoc.equals(followerLoc)) {
				inClearingFollowers.add(aFollower);
			}
		}

		ArrayList<CharacterWrapper> toRemove = new ArrayList<>();
		if (inClearingFollowers.size()==1) {
			toRemove.add(inClearingFollowers.get(0));
		}
		else {
			ArrayList<GameObject> list = new ArrayList<>();
			for (CharacterWrapper aFollower : inClearingFollowers) {
				list.add(aFollower.getGameObject());
			}
			RealmObjectChooser chooser = new RealmObjectChooser("Which follower(s) do you want to leave behind?",getCharacter().getGameObject().getGameData(),false);
			chooser.addObjectsToChoose(list);
			chooser.setVisible(true);
			if (chooser.pressedOkay()) {
				for (GameObject go : chooser.getChosenObjects()) {
					toRemove.add(new CharacterWrapper(go));
				}
			}
		}
		String myId = getCharacter().getGameObject().getStringId();
		for (CharacterWrapper aFollower : toRemove) {
			// Only DIRECT followers (those whose immediate guide is this character) can be ditched.
			// The chooser deliberately lists ALL in-clearing followers so the hidden guide cannot
			// deduce the chain structure, but selecting an indirect follower (one following a
			// sub-guide) has no effect — its direct guide is still following, so it stays in the chain.
			CharacterWrapper theirGuide = aFollower.getCharacterImFollowing();
			if (theirGuide == null || !myId.equals(theirGuide.getGameObject().getStringId())) {
				DebugUtility.diag("[IPD] doAbandonActionFollowers: " + aFollower.getGameObject().getName()
					+ " selected but is NOT a direct follower of " + getCharacter().getGameObject().getName()
					+ " (follows " + (theirGuide != null ? theirGuide.getGameObject().getName() : "nobody")
					+ ") -> no effect");
				continue;
			}
			// Silently skip followers who found the hidden guide — they're aware of the guide's
			// position and cannot be ditched. The guide can't hide from someone who already sees them.
			if (getCharacter().isHidden() && aFollower.foundHiddenEnemy(getCharacter().getGameObject())) {
				DebugUtility.diag("[IPD] doAbandonActionFollowers: " + aFollower.getGameObject().getName()
					+ " found hidden guide " + getCharacter().getGameObject().getName() + " -> cannot be ditched");
				continue;
			}
			if (!aFollower.hasActiveInventoryThisKey(Constants.LINKS)) {
				// Ditching happens during the pre-phase window, BEFORE this phase's dispatch increments
				// getNumberOfPerformedActionPhasesToday() (see ActionRow.java's addActionPhasePerformedToday()
				// call) — stamp with +1 to predict the value processReleasedFollowerBatch() will query
				// against once this phase's dispatch completes.
				int batchPhase = getCharacter().getNumberOfPerformedActionPhasesToday() + 1;
				aFollower.markReleasedFromGuide(getCharacter(), batchPhase);
				// Suppress removeActionFollower()'s own internal per-follower summon check (pass null dice) —
				// ActionRow.processReleasedFollowerBatch() performs ONE shared summon check for the whole batch.
				getCharacter().removeActionFollower(aFollower,null,null);
				abandonFollowerChain(getCharacter(), aFollower, myId, batchPhase);
			}
		}

		// Reset the list
		actionFollowers = getCharacter().getActionFollowers();
	}

	// PCT-Flow: step 2.i.a cascade — sub-followers of a ditched follower join the same Batch-NLF-PC-Pre.
	// See Phasing_Character_Turn_Flow.txt.
	private void abandonFollowerChain(CharacterWrapper topGuide, CharacterWrapper dropped, String batchGuideId, int batchPhase) {
		// RealmHostPanel flattens the entire follow-chain into the TOP guide's ACTION_FOLLOWER list;
		// intermediate guides (a ditched mid-chain follower like Captain) have an EMPTY list, so
		// dropped.getActionFollowers() would find nothing. Instead scan the top guide's flat list for
		// anyone whose immediate guide (getCharacterImFollowing()) is the dropped character — those are
		// dropped's sub-followers — remove them from the top guide's list, stop them, and recurse.
		String droppedId = dropped.getGameObject().getStringId();
		ArrayList<CharacterWrapper> subFollowers = new ArrayList<>();
		for (CharacterWrapper candidate : topGuide.getActionFollowers()) {
			CharacterWrapper theirGuide = candidate.getCharacterImFollowing();
			if (theirGuide != null && droppedId.equals(theirGuide.getGameObject().getStringId())) {
				subFollowers.add(candidate);
			}
		}
		for (CharacterWrapper subFollower : subFollowers) {
			DebugUtility.diag("[IPD] abandonFollowerChain: " + subFollower.getGameObject().getName()
				+ " stops following (its guide " + dropped.getGameObject().getName() + " was ditched)");
			// Same batch as the character that triggered this cascade — same guide, same phase.
			subFollower.markReleasedFromGuide(topGuide, batchPhase);
			topGuide.removeActionFollower(subFollower, null, null);
			RealmLogging.logMessage(subFollower.getGameObject().getName(),
				"Stops following (guide " + dropped.getGameObject().getName() + " was left behind).");
			abandonFollowerChain(topGuide, subFollower, batchGuideId, batchPhase);
		}
	}
	public void updatePanel() {
	}
	/**
	 * @return Returns the phaseManager.
	 */
	public PhaseManager getPhaseManager() {
		return phaseManager;
	}
	public void updatePhaseManagerInactiveThings() {
		if (phaseManager!=null) {
			phaseManager.updateInactiveThings();
		}
	}
	public void refreshPhaseManagerIcon() {
		getCharacterFrame().setCurrentPhaseManager(phaseManager);
	}
	public ActionRow getLastActionRow() {
		if (!actionRows.isEmpty()) {
			return actionRows.get(actionRows.size()-1);
		}
		return null;
	}
	/**
	 * This gets called when the player records a new action LIVE, like they will when the spell Prophecy is active,
	 * or they own the Timeless Jewel.
	 */
	public void processNewAction(String recordAction,String actionTypeCode,int count) {
		ActionRow ar = initActionRow(recordAction,actionTypeCode);
		ar.setCount(count);
		playNext(false);
		if (!ar.isCompleted() || ar.isCancelled()) { // moves down undiscovered paths are canceled but completed!
			actionRows.remove(actionRows.size()-1);
		}
		if (nextAction()!=null) { // This happens when you specify too many rests!
			playNext(false);
		}
		getGameHandler().getInspector().redrawMap();
		updateControls();
		model.fireTableDataChanged();
	}
	private void cancelAction() {	
		if (isFollowing) return;
				
		ActionRow ar = actionRows.get(currentActionRow);
		String removedAction = ar.getAction();
		actionRows.remove(ar);
		ArrayList<String> actions = new ArrayList<>(getCharacter().getCurrentActions());
		actions.remove(currentActionRow);
		getCharacter().setCurrentActions(actions);
		if (removedAction.startsWith(DayAction.MOVE_ACTION.getCode()) || removedAction.startsWith(DayAction.FLY_ACTION.getCode())) {
			getCharacter().rebuildClearingPlot();
		}
		ArrayList<String> actionTypeCodes = new ArrayList<>();
		Collection<String> c = getCharacter().getCurrentActionTypeCodes();
		if (c!=null && !c.isEmpty()) {
			actionTypeCodes.addAll(c);
			actionTypeCodes.remove(currentActionRow);
		}
		getCharacter().setCurrentActionTypeCodes(actionTypeCodes);
		updateControls();
	}
	public void startDaytimeRecord() {
		if (!isFollowing) {
			// First, remove all pending actions
			Collection<String> atcOld = getCharacter().getCurrentActionTypeCodes();
			ArrayList<String> atc = new ArrayList<>();
			if (atcOld!=null) {
				atc.addAll(atcOld);
			}
			Iterator<String> n=atc.iterator();
			getCharacter().clearCurrentActions();
			ArrayList<ActionRow> toRemove = new ArrayList<>();
			for (ActionRow ar:actionRows) {
				if (ar.getAction()!=null) { // ignore null action rows
					if (ar.isPending()) {
						toRemove.add(ar);
						String removed = ar.getAction();
						if (removed.startsWith(DayAction.MOVE_ACTION.getCode()) || removed.startsWith(DayAction.FLY_ACTION.getCode())) {
							// deleting a move, so delete a clearing plot
							getCharacter().chompClearingPlot();
						}
					}
					else {
						// Add it back
						getCharacter().addCurrentAction(ar.getAction());
						getCharacter().addCurrentActionValid(true);
						getCharacter().addCurrentActionTypeCode(n.next());
					}
				}
			}
			actionRows.removeAll(toRemove);
		
			// Next, start the toolbar
			startToolBar();
			updateControls();
		}
	}
	public void stopDaytimeRecord() {
		// Block the character
		getCharacter().setBlocked(true);
		updateControls();
	}
	private void startToolBar() {
		acm = new CharacterActionControlManager(getGameHandler(),getCharacter());
		acm.setRealmTurnPanel(this);
		acm.setIconStyle(getGameHandler().getIconSize());
		actionToolBar = new JToolBar();
		actionToolBar.setFloatable(false);
		acm.addActionButtons(actionToolBar);
		top.add(actionToolBar,"South");
	}
	public CharacterActionControlManager getActionControlManager() {
		return acm;
	}
	private void rollPendingActionsIntoView() {
		int showIndex = currentActionRow+2;
		while (showIndex>=actionTable.getRowCount()) {
			showIndex--;
		}
		Rectangle r = actionTable.getCellRect(showIndex,0,true);
		actionTable.scrollRectToVisible(r);
		actionTable.repaint();
	}
	public void doLosePhases(int phases) {
		getCharacter().addLostPhases(getCharacter().getLostPhases()+phases);
		// Find pending phases
		int pendingCount = 0;
		ArrayList<ActionRow> pendingPhases = new ArrayList<>();
		for (ActionRow ar:actionRows) {
			if (ar.isInvalidPlannedPhase()) {
				ar.setActionState(ActionState.Invalid);
			}
			if (ar.isPending()) {
				pendingPhases.add(ar);
				pendingCount += (ar.getPhaseCount()*ar.getCount());
			}
		}
		
		// Lose them
		if (phases>=pendingCount) {
			// Cancel all remaining phases
			for (ActionRow ar:pendingPhases) {
				ar.setCancelled(true);
			}
			if (getCharacter().canDoDaytimeRecord()) {
				JOptionPane.showMessageDialog(
						getMainFrame(),
						"Violent Storm caused the loss of "+phases+" phases.",
						"Violent Storm!!",
						JOptionPane.WARNING_MESSAGE);
			}
			else {
				JOptionPane.showMessageDialog(
						getMainFrame(),
						"Violent Storm caused the loss of all remaining phases.",
						"Violent Storm!!",
						JOptionPane.WARNING_MESSAGE);
			}
		}
		else {
			ActionRowChooser chooser = new ActionRowChooser(getMainFrame(),"Violent Storm!!",phases);
			chooser.setActionRows(pendingPhases);
			chooser.setLocationRelativeTo(getMainFrame());
			chooser.setVisible(true);
		}
	}
	
	public void endConditionalPermanentSpells(String key){
		CharacterWrapper character = getCharacter();
		ArrayList<SpellWrapper>toEnd = SpellUtility.getBewitchingSpellsWithKey(character.getGameObject(), key);	
		for(SpellWrapper ending:toEnd){
			ending.expireSpell();
		}
	}
}