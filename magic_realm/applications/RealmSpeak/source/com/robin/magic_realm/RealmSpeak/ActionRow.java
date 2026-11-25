package com.robin.magic_realm.RealmSpeak;

import java.util.*;

import javax.swing.*;

import com.robin.game.objects.GameData;
import com.robin.game.objects.GameObject;
import com.robin.game.objects.GamePool;
import com.robin.general.swing.*;
import com.robin.general.util.*;
import com.robin.magic_realm.components.*;
import com.robin.magic_realm.components.attribute.*;
import com.robin.magic_realm.components.attribute.DayAction.ActionId;
import com.robin.magic_realm.components.quest.CharacterActionType;
import com.robin.magic_realm.components.quest.Quest;
import com.robin.magic_realm.components.quest.requirement.QuestRequirementParams;
import com.robin.magic_realm.components.store.GuildStore;
import com.robin.magic_realm.components.store.Store;
import com.robin.magic_realm.components.swing.*;
import com.robin.magic_realm.components.table.*;
import com.robin.magic_realm.components.utility.*;
import com.robin.magic_realm.components.wrapper.CharacterWrapper;
import com.robin.magic_realm.components.wrapper.GameWrapper;
import com.robin.magic_realm.components.wrapper.HostPrefWrapper;
import com.robin.magic_realm.components.wrapper.SpellMasterWrapper;
import com.robin.magic_realm.components.wrapper.SpellWrapper;
import com.robin.magic_realm.components.wrapper.CharacterWrapper.ActionState;

public class ActionRow {
	private static final ImageIcon PENDING_ICON = null;
	private static final ImageIcon COMPLETED_ICON = IconFactory.findIcon("images/actions/greencheck.gif");
	private static final ImageIcon CANCELLED_ICON = IconFactory.findIcon("images/actions/redx.gif");
	private static final ImageIcon INVALID_ICON = IconFactory.findIcon("images/actions/ban.gif");
	
	public static final String SLEEPING = "Sleeping";
	
	public static boolean askAboutAbandoningFollowers = false;

	private ImageIcon icon;
	private String action;
	private String actionTypeCode;
	private String result;
	private boolean completed;
	private boolean cancelled;
	private boolean negate;
	
	private boolean autoMarkInventory;
	
	private String blankReason = null; // identifies a BLANK phase
	private boolean spawned = false; // identifies "spawned" actions that aren't recorded or tracked
	private boolean invalid = false; // INVALID phase: a real phase whose action is a no-op (illegal/impossible action). It still counts as a phase and still gets pre/post reaction dialogs; only the action dispatch is skipped.
	private boolean invalidPlanned = false; // identifies an phase, which was INVALID when planned

	private RealmTurnPanel turnPanel;
	private RealmGameHandler gameHandler;
	private CharacterWrapper character;
	private TileLocation location; // for moves only
	private DieRoller roller;
	
	private int count=1;
	private int bonusCount=0; // The number of "bonus" phases that don't apply towards the phase manager
	
	private ActionRow newAction = null;

	private boolean isContinuation = false;        // true when this row is the 2nd+ sub-phase of a split multi-phase action
	private boolean isActionNeedsFurtherPhases = false; // true when this row has been split — dispatch is deferred until the final phase
	private boolean phaseIndexSet = false;         // guards the phase-index/total set so re-entries into process() don't double-increment

	private RealmTable realmTable = null;

	private boolean isFollowing;
	
	private boolean ponyLock = false;

	/**
	 * For TESTING ONLY!!!!
	 */
	public ActionRow(String action,String actionTypeCode) {
		this.action = action;
		this.actionTypeCode = actionTypeCode;
		icon = CharacterWrapper.getIconForAction(action);
		result = "";
		completed = false;
		cancelled = false;
		roller = null;
	}

	/**
	 * Primary constructor. Creates an action row for a single recorded action that will be
	 * executed via {@link #process(HostPrefWrapper)}.
	 *
	 * @param turnPanel      the owning turn panel; provides game-handler access and action sequencing
	 * @param character      the character whose action this row represents
	 * @param action         the action code string (e.g. {@code "M-B14"} for a move, {@code "H"}
	 *                       for hide, {@code "R"} for rest). Multi-phase actions use comma-separated
	 *                       codes (e.g. {@code "M-B14,M-B14"} for a two-phase mountain move).
	 * @param actionTypeCode the clearing-type code recorded at the time the action was planned
	 *                       (e.g. {@code "NM"}, {@code "MN"}); used to restore action state on load
	 * @param isFollowing    {@code true} if this character is acting as a follower for this row;
	 *                       suppresses post-phase triggering and follower-release logic that only
	 *                       applies to the guide
	 */
	public ActionRow(RealmTurnPanel turnPanel,CharacterWrapper character, String action,String actionTypeCode,boolean isFollowing) {
		this.turnPanel = turnPanel;
		this.gameHandler = turnPanel.getGameHandler();
		this.character = character;
		this.action = action;
		this.actionTypeCode = actionTypeCode;
		this.isFollowing = isFollowing;
		icon = CharacterWrapper.getIconForAction(action);
		result = "";
		completed = false;
		cancelled = false;
		roller = null;
	}
	
	/**
	 * Table-roll constructor. Creates an action row whose execution is driven by rolling on
	 * {@code table} rather than dispatching a fixed action code. Used when an action resolves
	 * to a new table roll (e.g. a Loot roll that leads to a sub-table). {@code action} and
	 * {@code actionTypeCode} are left {@code null}; {@link #getAction()} returns {@code null}
	 * for these rows.
	 *
	 * @param turnPanel   the owning turn panel
	 * @param character   the character whose action this row represents
	 * @param table       the {@link RealmTable} to roll on when this row is processed
	 * @param isFollowing {@code true} if this character is acting as a follower
	 */
	private ActionRow(RealmTurnPanel turnPanel,CharacterWrapper character, RealmTable table,boolean isFollowing) {
		this.turnPanel = turnPanel;
		this.gameHandler = turnPanel.getGameHandler();
		this.character = character;
		this.action = null;
		this.actionTypeCode = null;
		this.isFollowing = isFollowing;
		icon = null;
		result = "";
		completed = false;
		cancelled = false;
		roller = null;
		realmTable = table;
	}
	public int getPhaseCount() {
		int pc = 1; // default
		if (action.indexOf(",")>=0) {
			StringTokenizer phases = new StringTokenizer(action,",");
			pc = phases.countTokens();
		}
		return pc;
	}

	public String toString() {
		String condition = cancelled?"cancelled":(completed?"completed":"pending");
		return action+" ("+condition+"): "+result;
	}

	/** Returns the raw action code string (e.g. {@code "M-B14"}, {@code "H"}, {@code "R"}). */
	public String getAction() {
		return action;
	}

	/** Returns the {@link ActionId} enum constant corresponding to this action's code. */
	public ActionId getActionId() {
		return CharacterWrapper.getIdForAction(action);
	}

	/**
	 * Executes the table roll for this table-roll action row. Rolls on {@code realmTable},
	 * applies the result to the character, and chains to a new row if the table produces a
	 * sub-table. If {@code foresightPossible} is {@code true} and the character holds the
	 * Foresight advantage, offers a cancel dialog before committing the result.
	 */
	private void handleTable(boolean foresightPossible) {
		result = realmTable.getTableName(false); // show the short name!
		String message = null;
		if (realmTable.hideRoller()) {
			message = realmTable.applyOne(character);
		}
		else {
			roller = DieRollBuilder.getDieRollBuilder(gameHandler.getMainFrame(),character).createRoller(realmTable);
			if (realmTable instanceof StealAttempt) {
				roller.addModifier(character.getStealAttempts());
			}
			boolean hasForesight = character.affectedByKey(Constants.FORESIGHT);
			boolean drinksActive = character.getGameObject().hasThisAttribute(Constants.DRINKS_BOUGHT);
			boolean foresightSpent = character.getGameObject().hasThisAttribute(Constants.FORESIGHT_USED);
			boolean foresightAvailable = hasForesight && !drinksActive && !foresightSpent;
			if (foresightPossible && foresightAvailable) {
				character.getGameObject().setThisAttribute(Constants.FORESIGHT_USED);
				int ret = JOptionPane.showConfirmDialog(
						new JFrame(),
						"Do you want to cancel your current activity?\n"+realmTable.getTableName(false)+" - "+roller.getStringResult(),
						"Foresight",
						JOptionPane.YES_NO_OPTION,JOptionPane.PLAIN_MESSAGE,character.getIcon());
				if (ret == JOptionPane.YES_OPTION) {
					negate = true;
					message = character.getGameObject().getName() + " negates result of "+realmTable.getTableName(false);
					// revert stats
					ArrayList<String> phaseChitIds = new ArrayList<>();
					if (character.getGameObject().hasThisAttribute(CharacterWrapper.PHASE_CHITS)) {
						for (String id : character.getGameObject().getThisAttributeList(CharacterWrapper.PHASE_CHITS)) {
							phaseChitIds.add(id);
						}
						if (!phaseChitIds.isEmpty()) {
							GameData gameData = character.getGameObject().getGameData();
							for (String id : phaseChitIds) {
								GameObject chitGo = gameData.getGameObject(id);
								RealmComponent chitRc = RealmComponent.getRealmComponent(chitGo);
								chitRc.setActivated(false);
								String spellId = chitGo.getThisAttribute(Constants.SPELL_ID);
								GameObject spellGo = gameData.getGameObject(Long.valueOf(spellId));
								SpellWrapper spell = new SpellWrapper(spellGo);
								spell.affectTargets(new JFrame(),GameWrapper.findGame(gameData),false,null);
								SpellMasterWrapper.getSpellMaster(gameData).addSpell(spell);
								character.unapplyPhaseChit(new JFrame(), chitGo, spell);
								character.getGameObject().add(chitGo);
							}
						}
					}
					if (character.getGameObject().hasThisAttribute(Constants.FORESIGHT_SAVED_STATS)) {
						for (String stat : character.getGameObject().getThisAttributeList(Constants.FORESIGHT_SAVED_STATS)) {
							if (stat.startsWith(Constants.FORESIGHT_SAVED_STATS_WISHED_STRENGTH)) {
								stat.replace(Constants.FORESIGHT_SAVED_STATS_WISHED_STRENGTH,"");
								character.setWishStrength(new Strength(stat));
							}
							else {
								StringTokenizer tokens = new StringTokenizer(stat,"_");
								String id = tokens.nextToken();
								String statusId = tokens.nextToken();
								for (CharacterActionChitComponent chit : character.getAllChits()) {
									if (chit.getGameObject().getStringId().matches(id)) {
										chit.setStateById(new Integer(statusId));
										break;
									}
								}
							}
						}
					}
				}
			}
			if (!negate) {
				message = realmTable.apply(character,roller);
				if (realmTable instanceof StealAttempt) {
					character.addStealAttempt();
				}
			}
		}
		if (message!=null) {
			result = result + " - " + message;
			gameHandler.updateCharacterFrames();
		}
		if (!negate && realmTable.getNewTable()!=null) {
			newAction = new ActionRow(turnPanel,character,realmTable.getNewTable(),isFollowing);
			newAction.handleTable();
		}
		completed = true;
	}

	/** Executes the table roll with Foresight cancellation enabled. */
	private void handleTable() {
		handleTable(true);
	}

	/** Returns the human-readable result string produced after this action executes. */
	public String getResult() {
		return result;
	}

	/**
	 * Returns a shallow copy of this row with the same character, action, action-type code,
	 * and following flag. The copy starts in the pending state with no result.
	 */
	public ActionRow makeCopy() {
		return new ActionRow(turnPanel,character,action,actionTypeCode,isFollowing);
	}

	/** Sets the phase-repeat count (used by Rest and other multi-count actions). */
	public void setCount(int val) {
		count = val;
	}

	/** Returns the phase-repeat count. */
	public int getCount() {
		return count;
	}

	/**
	 * Returns the number of bonus rest phases granted beyond the recorded count (e.g. by a
	 * magic item or character ability). Bonus phases contribute to the total asterisks rested
	 * but do not count against the phase manager's phase limit.
	 */
	public int getBonusCount() {
		return bonusCount;
	}

	/** Increments the phase-repeat count by one. */
	public void incrementCount() {
		count++;
	}
	
	/** Returns the action icon, or {@code null} for table-roll rows. */
	public ImageIcon getIcon() {
		return icon;
	}

	/**
	 * Returns a human-readable description of this action, including its result if one has
	 * been produced. Returns an error string if the action is blank or invalid.
	 */
	public String getDescription() {
		String description = "";
		if (blankReason!=null) {
			return "Invalid recorded action!  Blank Phase: "+blankReason;
		}
		if (invalid) {
			return "Invalid phase!";
		}
		ActionId id = CharacterWrapper.getIdForAction(action);
		if (ActionId.Hide==id) {
			description = "Hide";
		}
		else if (ActionId.Move==id) {
			description = "Move to " + location.clearing.getDescription();
			if (ponyLock) {
				description = description + " (Non-Pony Move)";
			}
		}
		else if (ActionId.Offroad==id) {
			description = "Offroad Travel";
			if (ponyLock) {
				description = description + " (Non-Pony Move)";
			}
		}
		else if (ActionId.Search==id) {
			description = "Search";
		}
		else if (ActionId.Trade==id) {
			description = "Trade";
		}
		else if (ActionId.Steal==id) {
			description = "Steal";
		}
		else if (ActionId.Rest==id) {
			description = "Rest "+count+" time"+(count==1?"":"s");
		}
		else if (ActionId.Alert==id) {
			description = "Alert"+(isFollowing?" (Optional)":"");
		}
		else if (ActionId.Hire==id) {
			description = "Hire";
		}
		else if (ActionId.Follow==id) {
			description = "Follow";
		}
		else if (ActionId.Spell==id) {
			description = "Enchant";
		}
		else if (ActionId.SpellPrep==id) {
			description = "Enchant Meditating";
		}
		else if (ActionId.EnhPeer==id) {
			description = "Enhanced Peer";
		}
		else if (ActionId.Fly==id) {
			description = "Fly to " + location.tile.getTileName();
		}
		else if (ActionId.RemSpell==id) {
			description = "Remote Spell";
		}
		else if (ActionId.Cache==id) {
			description = "Cache";
		}
		else if (ActionId.Heal==id) {
			description = "Heal";
		}
		else if (ActionId.Repair==id) {
			description = "Repair";
		}
		else if (ActionId.Fortify==id) {
			description = "Fortify";
		}
		if (result!=null && result.trim().length()>0) {
			return description + " - " + result;
		}
		return description;
	}
	
	/** Returns the icon representing the current state of this action (pending, completed, cancelled, invalid). */
	public ImageIcon getStatusIcon() {
		switch(getActionState()) {
			case Pending:	return PENDING_ICON;
			case Invalid:	return INVALID_ICON;
			case Completed:	return COMPLETED_ICON;
			case Cancelled:	return CANCELLED_ICON;
		}
		throw new IllegalStateException("Unknown status");
	}

	/** Derives the current {@link ActionState} from the {@code cancelled}, {@code completed}, and {@code invalid} flags. */
	private ActionState getActionState() {
		ActionState state = ActionState.Cancelled;
		if (invalid) {
			state = ActionState.Invalid;
		}
		if (!cancelled) {
			if (completed) {
				state = ActionState.Completed;
			}
			else {
				state = ActionState.Pending;
			}
		}
		return state;
	}

	/** Resets all state flags and applies the given {@link ActionState}. */
	public void setActionState(ActionState state) {
		completed = false;
		cancelled = false;
		invalid = false;
		switch(state) {
			case Pending:
				break;
			case Invalid:
				completed = true;
				invalid = true;
				break;
			case Completed:
				completed = true;
				break;
			case Cancelled:
				completed = true;
				cancelled = true;
				break;
		}
	}

	/** Returns {@code true} if this action has not yet completed or been cancelled. */
	public boolean isPending() {
		return !cancelled && !completed;
	}

	/** Returns the target {@link TileLocation} for move-type actions; {@code null} for others. */
	public TileLocation getLocation() {
		return location;
	}

	/** Sets the target {@link TileLocation} for move-type actions. */
	public void setLocation(TileLocation location) {
		this.location = location;
	}

	/** Returns {@code true} if this action was cancelled (e.g. blocked, sleeping, or negated). */
	public boolean isCancelled() {
		return cancelled;
	}

	/**
	 * Returns {@code true} if this row was created by {@link #splitMultiPhaseAction()} to carry
	 * the remaining phases of a multi-phase action. For example, a mountain move encoded as
	 * {@code "M-B14,M-B14"} is split into a first-phase row ({@code "M-B14"}) and a continuation
	 * row ({@code "M-B14"}) that is queued immediately after. The continuation inherits the same
	 * target location and following state, and is inserted into the turn sequence via
	 * {@code newAction}. Continuation rows process normally through all gates including pre-phase
	 * and post-phase dialogs. The flag is used by {@link RealmTurnPanel} only to suppress
	 * {@code setSpawned()} and the immediate {@code logAction()} call that apply to other
	 * spawned rows (e.g. cursed search results).
	 */
	public boolean isContinuation() {
		return isContinuation;
	}

	/** Sets the cancelled flag directly. Prefer {@link #setActionState} for normal state transitions. */
	public void setCancelled(boolean cancelled) {
		this.cancelled = cancelled;
	}

	/**
	 * Returns {@code true} if this action's dispatch has finished (whether successfully or
	 * cancelled). Does not reflect post-phase dialog resolution — post-phase state is tracked
	 * separately via {@code getNeedsPostPhaseActivityDecision()} and {@link #isPostPhasePending()}.
	 */
	public boolean isCompleted() {
		return completed;
	}

	/** Sets the completed flag directly. Prefer {@link #setActionState} for normal state transitions. */
	public void setCompleted(boolean completed) {
		this.completed = completed;
	}
	
	/**
	 * If the action does not keep the character airborne (i.e. it is not Fly, and not an
	 * Alert/Enhanced-Peer under the ADV_FLYING_ACTIVITIES option), lands the character and
	 * checks for monster blocking at the new location.
	 */
	public void landCharacterIfNeeded() {
		ActionId id = CharacterWrapper.getIdForAction(action);
		HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(gameHandler.getClient().getGameData());
		boolean isFlying = id == ActionId.Fly;
		boolean flyingActivityAllowed = hostPrefs.hasPref(Constants.ADV_FLYING_ACTIVITIES) && (id == ActionId.Alert || id == ActionId.EnhPeer);
		boolean mustLand = !isFlying && !flyingActivityAllowed;
		if (mustLand) {
			// Make sure character is on the ground if not flying
			if (character.land(gameHandler.getMainFrame())) {
				// Check for blocking immediately
				if (!character.isBlocked() && RealmUtility.willBeBlocked(character,isFollowing,true)) {
					character.setBlocked(true);
				}
				gameHandler.getInspector().redrawMap();
			}
		}
	}

	/**
	 * Executes this action row. Called repeatedly by {@link RealmTurnPanel}'s game loop until
	 * the action settles. Returns early (leaving the row pending) when any gate is unresolved:
	 * <ul>
	 *   <li><b>Blocked</b>: character is already blocked — action is cancelled immediately.</li>
	 *   <li><b>Sleep</b>: character must sleep this phase — action is cancelled with result "Sleeping".</li>
	 *   <li><b>Post-phase pending</b> ({@link #isPostPhasePending()}): the previous phase's
	 *       post-phase dialogs are still open; the coming pre-phase must not fire until last phase's
	 *       post-phase is resolved.</li>
	 *   <li><b>Pre-phase</b> ({@link #handlePrePhase}): at least one character in the clearing
	 *       needs to respond before the phase's action can proceed.</li>
	 * </ul>
	 * Follower rows skip all of the above gates — they are processed implicitly through their
	 * guide's turn.
	 * <p>
	 * Multi-phase actions (comma-separated action string, e.g. {@code "M-B14,M-B14"}) are split
	 * by {@link #splitMultiPhaseAction()} into a first-phase row and a continuation queued after.
	 * <p>
	 * On completion, {@code completed = true} is set and the action is logged via {@link #logAction()}.
	 * {@link #triggerPostPhase()} is then called within {@code process()} to set post-phase flags
	 * and schedule dialog updates; the dialogs themselves appear asynchronously after {@code process()}
	 * returns (via {@code SwingUtilities.invokeLater}). The next action's {@code process()} call is
	 * held by {@link #isPostPhasePending()} until all post-phase dialogs are resolved.
	 * On the final phase of the day, {@link #releaseLastPhaseFollowers()} runs immediately after
	 * {@link #triggerPostPhase()} — both are called synchronously within {@code process()}, before
	 * the post-phase dialogs appear. {@code triggerPostPhase()} runs first so that followers are
	 * still in {@code getActionFollowers()} when the clearing is scanned, ensuring they are excluded
	 * from post-phase participants before being removed from the guide's list.
	 */
	public void process() {
		// The host prefs are needed for several checks below, so fetch them once at the start of the row.
		HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(gameHandler.getClient().getGameData());
		boolean isExecutableAction = blankReason == null && !invalid;

		// "character" here means a character, hired leader, or controlled monster.
		// Followers skip this block — they are processed implicitly through their guide's turn.
		// Blocked/sleeping characters cancel immediately without entering the gate sequence.
		// Post-phase pending guard fires before pre-phase: post-phase from the previous action
		// must settle before pre-phase reactions for the coming action are evaluated.
		if (!isFollowing) {
			if (character.isMistLike()) {
				// PCT-Flow PCTF-6vii fallback — guide is mist-like at the START of this action's
				// process() call; any followers who survived to here should have been released by
				// TransmorphEffect at energize time, but re-energize (e.g. a follower plays a color
				// chit to re-activate the guide's Melt into Mist) doesn't re-fire TransmorphEffect,
				// so this catch-all releases any stragglers. Runs BEFORE addActionPhasePerformedToday()
				// increments the count, so stamp with +1 — the pre-increment counterpart to
				// TransmorphEffect's post-increment stamp (no +1) for the same final batch value.
				// Suppress removeActionFollower()'s own internal summon — the batch performs ONE shared
				// summon check instead.
				for (CharacterWrapper follower : character.getActionFollowers()) {
					if (!follower.getGameObject().hasThisAttribute(Constants.IGNORE_MIST_LIKE)) {
						int stamp = character.getNumberOfPerformedActionPhasesToday()+1;
						DebugUtility.diag("[IPD] ActionRow mist-fallback PCTF-6vii: guide=" + character.getGameObject().getName()
							+ " releasing follower=" + follower.getGameObject().getName()
							+ " stamp=" + stamp + " (phases-today=" + (stamp-1) + "+1)");
						RealmLogging.logMessage(character.getGameObject().getName(),
							follower.getGameObject().getName() + " can no longer follow (guide is mist-like).");
						follower.markReleasedFromGuide(character, stamp);
						character.removeActionFollower(follower, null, null);
					}
				}
				gameHandler.updateCharacterFramesWithoutMap();
			}

			if (character.isBlocked()) {
				gameHandler.broadcast(character.getGameObject().getName(),"BLOCKED - Cannot perform action "+action);
				cancelled = true;
				result = "BLOCKED";
				return;
			}

			checkSleep();
			if (character.isSleep()) {
				cancelled = true;
				result = SLEEPING;
				return;
			}

			// Pre-phase (and the post-phase-pending gate) apply to EVERY non-cancelled phase, NOT just
			// executable ones. A blank/invalid phase is still a real phase — its action simply becomes a
			// no-op — and other characters in the clearing can still react to it. Only the action
			// DISPATCH below is gated on isExecutableAction; the reaction windows are not. (Cancelled
			// phases — blocked/sleeping — already returned early above, so reaching here means the phase
			// is happening.)
			{
				boolean postPending = isPostPhasePending();
				DebugUtility.diag("[IPD] process() char=" + character.getGameObject().getName() + " action=" + action
					+ " isExecutableAction=" + isExecutableAction + " isPostPhasePending=" + postPending);
				if (postPending) { DebugUtility.diag("[IPD]   -> DEFER (post-phase still pending)"); return; }
				// Store total phase count and current sub-phase index before handlePrePhase fires so
				// the dialog header can show ordinal info for multi-phase actions. Non-continuation
				// rows start a new action (P=1, PTOT=phaseCount); continuation rows increment P.
				if (!phaseIndexSet) {
					if (!isContinuation) {
						character.setCurrentActionPhaseTotal(getPhaseCount());
						character.setCurrentActionPhaseIndex(1);
					} else {
						character.setCurrentActionPhaseIndex(character.getCurrentActionPhaseIndex() + 1);
					}
					phaseIndexSet = true;
				}
				boolean prePending = handlePrePhase(hostPrefs);
				DebugUtility.diag("[IPD] process() char=" + character.getGameObject().getName() + " action=" + action
					+ " handlePrePhase deferred=" + prePending);
				if (prePending) return;
			}
		}

		// MULTI-PHASE SPLIT: a comma in the action string (e.g. "M-B14,M-B14" for a mountain move,
		// "M-B14,M-B14,M-B14" for a 3-phase weather move) means multiple phases are required. Split
		// at the first comma so each sub-phase gets its own full pre/post-phase cycle. Intermediate
		// phases skip dispatch (isActionNeedsFurtherPhases); only the final phase executes the action.
		// Continuations are split the same way — this handles N phases for any N.
		boolean actionContainsCommas = action != null && action.indexOf(',') >= 0;
		if (actionContainsCommas) {
			splitMultiPhaseAction();
		}

		// In-phase dialog: followers of a guide doing Rest or Alert (or Hide/Spell when the matching
		// host option is on) get a reaction window before the guide's action executes. handleInPhase()
		// flags eligible followers and returns true while any of their decisions are still pending,
		// which parks this row until they finish.
		if (handleInPhase()) return;

		// FORESIGHT SNAPSHOT + ACTION DISPATCH
		//
		// completed=true is the optimistic default. Individual doXxxAction() methods set it to false if
		// the action fails or is interrupted mid-execution (e.g. a move into a blocked road, a search
		// that finds nothing, a hire that the native refuses). RealmTurnPanel checks completed after
		// process() returns to decide whether to advance the turn or stay on this row.
		//
		// BLANK / INVALID guard: blankReason!=null means this row was deliberately replaced with a
		// blank phase (e.g. illegal sunlight use in a cave — see RealmTurnPanel.playNext). invalid
		// means the action was never legal. Both skip the dispatch block entirely; the row is still
		// marked completed so the turn sequence advances past it.
		//
		// FORESIGHT: if the character has the Foresight advantage and hasn't used it this phase, we
		// snapshot the character's current wish-strength and all chit states into FORESIGHT_SAVED_STATS
		// before the action mutates anything. If the action goes badly, Foresight allows the player
		// to roll back to this snapshot (the rollback logic lives elsewhere).
		//
		// autoMarkInventory: most actions don't require the player to select which item they used, so
		// we default to marking all inventory as "not new" after the action. Trade, Search, Cache, and
		// Repair set this to false because they manage inventory visibility themselves.
		//
		// ACTION DISPATCH: a simple if/else chain maps the action's ActionId enum to a private
		// doXxxAction() method. Each method is responsible for the full resolution of that action type:
		//   - doMoveAction():   moves the character token to the target clearing; triggers road blocks,
		//                       hidden-path discovery, and follower movement.
		//   - doHideAction():   rolls to set the character hidden; result depends on chit strength.
		//   - doSearchAction(): rolls on the appropriate search table for the clearing type.
		//   - doTradeAction():  opens the trade dialog with the native group in the clearing.
		//   - doRestAction():   recovers one fatigued or wounded chit.
		//   - doAlertAction():  readies an alerted weapon or armor chit.
		//   - doHireAction():   attempts to hire a native leader.
		//   - doSpellAction():  enchants a tile or activates spell chits with color magic.
		//   - (Follow is intentionally excluded — followers are set up during birdsong, not here.)
		//   - doEnhancedPeerAction(), doFlyAction(), doRemoteSpellAction(), doCacheAction(),
		//     doHealAction(), doRepairAction(), doFortifyAction(): less common actions.
		//
		// logAction() records the action result to the game log after dispatch so all paths
		// (completed, blank, or invalid) produce a log entry.
		//
		// The final isActive() check covers the rare case where an action kills the character mid-
		// execution (e.g. a fatigue/wound from a fly chit). If the character died during their own
		// action, there is nothing left to post-process.
		completed = true; // the default - can be modified if there are problems

		// PCT-Flow: step 6.iii — the phase action itself executes here (dispatch switch below). See
		// Phasing_Character_Turn_Flow.txt.
		if (isExecutableAction && !isActionNeedsFurtherPhases) {
			// Foresight snapshot: before the action mutates anything, save the character's current
			// state so it can be rolled back if the player exercises Foresight to cancel the action.
			boolean hasForesight = character.affectedByKey(Constants.FORESIGHT);
			boolean foresightAlreadyUsedThisPhase = character.getGameObject().hasThisAttribute(Constants.FORESIGHT_USED);
			if (hasForesight && !foresightAlreadyUsedThisPhase) {
				// Save wished strength (from Wish spell result 6), if active — it overrides combat
				// strength and must be restored exactly if the action is cancelled via Foresight.
				Strength wishStrength = character.getWishStrength();
				if (wishStrength != null) {
					character.getGameObject().addThisAttributeListItem(Constants.FORESIGHT_SAVED_STATS, Constants.FORESIGHT_SAVED_STATS_WISHED_STRENGTH + wishStrength.getChitString());
				}
				// Save the state ID of every action chit so fatigue/wound changes can be undone.
				for (CharacterActionChitComponent chit : character.getAllChits()) {
					character.getGameObject().addThisAttributeListItem(Constants.FORESIGHT_SAVED_STATS, chit.getGameObject().getStringId() + "_" + chit.getStateId());
				}
			}
			
			autoMarkInventory = true;
			ActionId id = CharacterWrapper.getIdForAction(action);
			if (ActionId.Hide==id) {
				doHideAction();
			}
			else if (ActionId.Move==id) {
				doMoveAction();
			}
			else if (ActionId.Offroad==id) {
				doOffroadAction();
			}
			else if (ActionId.Search==id) {
				autoMarkInventory = false;
				doSearchAction();
			}
			else if (ActionId.Trade==id) {
				autoMarkInventory = false;
				boolean tj = character.canDoDaytimeRecord();
				doTradeAction();
				if (tj!=character.canDoDaytimeRecord()) {
					// Something happened, so BLOCK!!
					character.setBlocked(true);
				}
			}
			else if (ActionId.Steal==id) {
				doStealAction();
			}
			else if (ActionId.Rest==id) {
				doRestAction();
			}
			else if (ActionId.Alert==id) {
				doAlertAction();
			}
			else if (ActionId.Hire==id) {
				doHireAction();
			}
			//else if (ActionId.Follow==id) {
				// This is handled differently - not here!
			//}
			else if (ActionId.Spell==id) {
				doSpellAction();
			}
			//else if (ActionId.SpellPrep==id) {
				// does nothing
			//}
			else if (ActionId.EnhPeer==id) {
				doEnhancedPeerAction();
			}
			else if (ActionId.Fly==id) {
				doFlyAction();
			}
			else if (ActionId.RemSpell==id) {
				doRemoteSpellAction();
			}
			else if (ActionId.Cache==id) {
				autoMarkInventory = false;
				doCacheAction();
			}
			else if (ActionId.Heal==id) {
				doHealAction();
			}
			else if (ActionId.Repair==id) {
				autoMarkInventory = false;
				doRepairAction();
			}
			else if (ActionId.Fortify==id) {
				doFortifyAction();
			}
			
			if (autoMarkInventory) {
				character.markAllInventoryNotNew();
			}
			
			logAction();
			
			if (!character.isActive()) {
				return;
			}
		}
		
		// ── POST-ACTION CLEANUP ─────────────────────────────────────────────────────────────
		//
		// Runs unconditionally after the dispatch block (whether the action was blank, invalid, or
		// fully executed). The one exception is the isActive() early-return above — a dead character
		// skips everything from here on.
		//
		// SECOND SLEEP CHECK: checkSleep() is called again because some actions can exhaust chits
		// (e.g. a fly chit fatiguing, a wound from a fall) that push the character into sleep. If
		// the character fell asleep during the action itself we need to know before evaluating blocking.
		checkSleep();
		//
		// NO_HIDE ITEM: some clearings contain items or effects with the NO_HIDE key (e.g. certain
		// dwellings or map cards). If one is present in the character's current clearing, the character
		// — and every other character in that clearing — is forcibly revealed. This check runs after
		// movement so it fires correctly when a character just moved into a NO_HIDE clearing.
		GameObject noHideItem = ClearingUtility.getItemInClearingWithKey(location,Constants.NO_HIDE);
		if (noHideItem!=null) {
			character.setHidden(false);
			for (RealmComponent rc:location.clearing.getClearingComponents()) {
				if (rc.isCharacter()) {
					(new CharacterWrapper(rc.getGameObject())).setHidden(false);
				}
			}
		}
		//
		// PER-PHASE ATTRIBUTE CLEANUP: three attributes are cleared after every action:
		//   - DRINKS_BOUGHT: native goodwill bonus from buying drinks lasts only one phase.
		//   - FORESIGHT_USED: prevents Foresight from snapshotting more than once per phase.
		//   - FORESIGHT_SAVED_STATS: the snapshot itself; cleared so stale data can't be replayed.
		character.getGameObject().removeThisAttribute(Constants.DRINKS_BOUGHT);
		character.getGameObject().removeThisAttribute(Constants.FORESIGHT_USED);
		character.getGameObject().removeThisAttribute(Constants.FORESIGHT_SAVED_STATS);
		//
		//   - MEDITATE_DISCOVER_SITES: if the character performed a meditation action, they
		//     automatically discover all treasure location chits in their current clearing. This runs
		//     here (after the action) so the clearing reflects the post-move location.
		if (character.getGameObject().hasThisAttribute(Constants.MEDITATE_DISCOVER_SITES)) {
			TileLocation current = character.getCurrentLocation();
			if (current.isInClearing()) {
				for (RealmComponent rc : current.clearing.getClearingComponents(false)) {
					if (rc.isTreasureLocation()) {
						character.addTreasureLocationDiscovery(rc.getGameObject().getName());
					}
				}
			}
		}
		//
		// -- POST-Action CLEANUP COMPLETE
				
		// completed defaults to true (set above). doXxxAction() methods set it false if the action
		// needs further resolution (e.g. blocked mid-move, native refused hire, awaiting input).
		// Only run storm/blocking/logging when the action actually finished this process() call.
		DebugUtility.diag("[IPD] process() char=" + character.getGameObject().getName() + " action=" + action
			+ " completed=" + completed + " (post-action block " + (completed ? "WILL run" : "SKIPPED — not yet completed") + ")");
		if (completed) {
			// Check for Violent Storm
			if (willBeAffectedByStorm()) {
				TileLocation current = character.getCurrentLocation();
				int phasesLost1 = current.tile.getGameObject().getThisInt(Constants.SP_STORMY);
				int phasesLost2 = current.tile.getGameObject().getThisInt(Constants.EVENT_VIOLENT_STORM);
				int phasesLost = phasesLost1+phasesLost2;
				gameHandler.broadcast(character.getGameObject().getName(),"Caught in Violent Storm!!  Loses "+phasesLost+" phases.");
				turnPanel.doLosePhases(phasesLost);
				character.setStormed(true);
			}
		
			// Append this action to the character's persistent daily log (action code, state, result, roll).
			// The log count drives getNumberOfPerformedActionPhasesToday(), which gates pre/post-phase stamps.
			character.addActionPhasePerformedToday(action,getActionState(),result,roller);
			// CURRENT_ACTION_PHASE_TOTAL is intentionally left set here so the post-phase dialog
			// header can read M. The next non-continuation action overwrites it naturally.
			
			// 1st-edition phase-end color chit interruption (FE_PHASE_END_PLAYING_COLOR_CHIT ON only).
			// In 1st edition, non-phasing characters play color chits at phase-END rather than phase-start.
			// This block evaluates who qualifies and defers block evaluation until they resolve.
			// NOTE: triggerPostPhase() (below) handles the interphase-dialogs post-phase system and runs
			// for both editions. These two mechanisms are parallel paths, not duplicates.
			// TBD (deferred, see Phasing_Character_Turn_Flow.txt step 8.i / Batch-NLF-Post): a guide can
			// become unfollowable to some followers as a RESULT of color chits played here at phase-end —
			// those newly-freed followers ("Batch-NLF-Post") are not currently wired into
			// ActionRow.markReleasedFromGuide()/processReleasedFollowerBatch() at all. Deliberately
			// deferred: this path is 1st-edition-only and untouched by any 3rd-edition testing this
			// session. If ever built, it must stay a SEPARATE batch from Batch-NLF-1 (its membership
			// isn't known until this block runs, i.e. mid phase-end) with its own EOCTMS, deduplicated
			// against Batch-NLF-1's per the spec's step 11.a: only fire in the PC's clearing if
			// Batch-NLF-1 didn't already cause one there.
			boolean blockEvaluation = true;
			if (hostPrefs.hasPref(Constants.FE_PHASE_END_PLAYING_COLOR_CHIT)) {
				TileLocation current = character.getCurrentLocation();
				int actionPhasesPerformed = character.getNumberOfPerformedActionPhasesToday();
				boolean interruptionAlreadyOccured = character.getColorChitInterruptionActionCountPhaseEnd() == actionPhasesPerformed;
				character.setColorChitInterruptionActionCountPhaseEnd(actionPhasesPerformed);
				ArrayList<GameObject> livingCharacters = RealmUtility.getLivingCharacters(gameHandler.getClient().getGameData());
				for (GameObject livingCharacter : livingCharacters) {
					if (!interruptionAlreadyOccured) new CharacterWrapper(livingCharacter).removeAllColorChitInterruptPhaseEndDecisions();
				}
				if (current.isInClearing()) {
					for (RealmComponent rc :current.clearing.getClearingComponents()) {
						if (rc.isPlayerControlledLeader()) {
							new CharacterWrapper(rc.getGameObject()).checkForColorChitInterruptionState(current,false,true);
						}
					}
				}
				gameHandler.updateCharacterFramesWithoutMap();
				ArrayList<RealmComponent> interrupters = character.getPossibleColorChitInterrupters(current,false,true);
				if (interrupters!=null && !interrupters.isEmpty()) {
					character.setNeedsBlockEvaluation(true);
					blockEvaluation = false;
					for (GameObject livingCharacter : livingCharacters) {
						new CharacterWrapper(livingCharacter).setNeedsReactDecision(false);
					}
				}
			}
			
			if (blockEvaluation) {
				for (GameObject livingCharacter : RealmUtility.getLivingCharacters(gameHandler.getClient().getGameData())) {
					if (hostPrefs.hasPref(Constants.OPT_BLOCKING_PHASES)) {
						new CharacterWrapper(livingCharacter).removeAllReactDecisions();
					}
					new CharacterWrapper(livingCharacter).setInterruptPhaseDecision(false);
				}
				gameHandler.updateCharacterFramesWithoutMap();
			}

			// Notify post-phase participants and release end-of-turn followers. Fires for EVERY
			// non-follower phase, including blank/invalid no-op phases — the action did nothing, but
			// the phase still happened and other characters in the clearing can still react to it.
			// (Only follower rows are skipped; they are handled via their guide.)
			// triggerPostPhase() only SETS flags here — it does not wait for them to be resolved.
			// releaseLastPhaseFollowers()/processReleasedFollowerBatch() must NOT run immediately after:
			// followers still with the guide at day's end may only be released once post-phase for
			// THIS phase (which can include the guide's own blocking decision) has actually been
			// resolved by whoever needs to decide — otherwise the batch's shared EOCTMS can appear
			// before the guide's own phase-end dialog is even dismissed. Both are instead deferred to
			// RealmTurnPanel.updateControls()'s level-check on !isAwaitingPostPhaseDecision(), which
			// fires once post-phase has genuinely settled (or immediately, if nobody ever needed to react).
			DebugUtility.diag("[IPD] post-action char=" + character.getGameObject().getName() + " action=" + action
				+ " isFollowing=" + isFollowing + " isExecutableAction=" + isExecutableAction
				+ (!isFollowing ? " -> triggerPostPhase (release+batch deferred to post-phase resolution)" : " -> SKIP (follower row)"));
			if (!isFollowing) {
				triggerPostPhase();
			}
		}
	}

	/**
	 * Evaluates whether a pre-phase segment is needed before the current action executes,
	 * sets {@code NeedsPrePhaseActivityDecision} and {@code PrePhaseActivityActionCount} on
	 * qualifying characters as needed, and reports whether the action must be deferred.
	 * <p>
	 * Two independent conditions trigger a non-phasing character's pre-phase segment:
	 * <ul>
	 *   <li><b>Active followers of the phasing guide</b> with Reacting ON always qualify.
	 *       Followers may use the pre-phase segment to rearrange belongings, trade with anyone in
	 *       the clearing, play color chits, pick up mission chits, or choose to stop following —
	 *       all of these are available every phase, so followers are unconditionally eligible.</li>
	 *   <li><b>Non-followers</b> with Reacting ON who hold color chits qualify only in
	 *       3rd-edition mode ({@code FE_PHASE_END_PLAYING_COLOR_CHIT} absent). In 1st-edition, color
	 *       chit play shifts to post-phase, leaving non-followers nothing to do pre-phase.</li>
	 * </ul>
	 * When at least one qualifying character exists and the segment has not already fired for this
	 * action (action-count guard via {@code getPrePhaseActivityActionCount()}), the phasing
	 * character's own {@code NeedsPrePhaseActivityDecision} flag is set, which causes CharacterFrame
	 * to show the "Done: Pre-Phase" button. The qualifying non-phasing characters must wait for the
	 * phasing character to click that button before their own pre-phase dialogs fire (their flags
	 * are set by the phasing character's {@code doPrePhaseActivities()} clearing-walk at that point).
	 * <p>
	 * Post-phase is always fully resolved before this method runs (the {@code isPostPhasePending()}
	 * gate in {@code process()} returns early otherwise), so a non-phasing character never has both
	 * a pre-phase and a post-phase decision outstanding at the same time -- the post-phase (blocking)
	 * dialog and the pre-phase dialog are strictly sequential, never merged.
	 * <p>
	 * After flags are set, the method scans the clearing: if any player-controlled leader still has
	 * the pre-phase flag set, it returns {@code true} to defer the action.
	 *
	 * A hidden phasing guide whose upcoming action is a move may release followers who cannot
	 * detect them during the pre-phase window, before the move executes.
	 *
	 * @param hostPrefs game-wide host preferences; consulted to determine whether pre-phase
	 *                  color-chit play is active ({@code FE_PHASE_END_PLAYING_COLOR_CHIT} absent
	 *                  = 3rd-edition default = color chits trigger pre-phase)
	 * @return {@code true} if any player-controlled leader in the current clearing has an
	 *         unresolved pre-phase decision and the action must not yet execute;
	 *         {@code false} if the action may proceed
	 */
	/**
	 * Whether {@code reactor} is eligible for a pre-phase reaction dialog during {@code phasing}'s
	 * action: they must have Reactions ON, and be either an active follower of the phasing character
	 * (who may choose to stop following) or a color-chit holder in 3rd-edition mode (who may play
	 * color chits). Shared by ActionRow (deciding whether to open the pre-phase gate) and
	 * CharacterFrame (flagging the actual reactors when the phasing char clicks "Done: Pre-Phase"),
	 * so the two can never drift apart.
	 */
	static boolean isEligiblePrePhaseReactor(CharacterWrapper phasing, CharacterWrapper reactor, HostPrefWrapper hostPrefs) {
		if (!reactor.isReacting()) return false;
		boolean isFollower = phasing.getActionFollowers().stream()
			.anyMatch(f -> f.getGameObject().equals(reactor.getGameObject()));
		boolean canPlayColorChits = !reactor.getColorMagicChits().isEmpty()
			&& !hostPrefs.hasPref(Constants.FE_PHASE_END_PLAYING_COLOR_CHIT);
		return isFollower || canPlayColorChits;
	}

	/**
	 * The pre-phase gate for the phasing character's upcoming action. Two clean steps:
	 * <ol>
	 *   <li><b>Setup (once per action phase):</b> if any eligible reactor is in the clearing, flag
	 *       the phasing character (which shows the "Done: Pre-Phase" button). The reactors are NOT
	 *       flagged here — they wait until the phasing character clicks Done, at which point
	 *       {@code CharacterFrame.doPrePhaseActivities()}'s clearing-walk flags them.</li>
	 *   <li><b>Gate:</b> defer the action while ANY player-controlled leader in the clearing still
	 *       holds a pre-phase decision — the phasing character (until they click Done) or a reactor
	 *       (until they submit).</li>
	 * </ol>
	 * The single guard against re-running setup on every polled {@code process()} call is the
	 * phasing character's {@code PrePhaseActivityActionCount}: it records which action phase (by
	 * performed-count) the gate was already opened for. Using the performed-count rather than a
	 * plain boolean means it auto-distinguishes each successive action with no manual reset.
	 */
	// PCT-Flow: step 4 — flags eligible NPCs so their phase-start dialogs auto-show (steps 4-5's gate:
	// PC's action dispatch is deferred, per the return value below, until every flagged NPC submits).
	// See Phasing_Character_Turn_Flow.txt.
	private boolean handlePrePhase(HostPrefWrapper hostPrefs) {
		if (character.isMinion()) return false; // minions have no independent pre-phase activity

		TileLocation loc = character.getCurrentLocation();
		if (loc == null || !loc.isInClearing()) return false; // pre-phase only applies in a clearing

		int perf = character.getNumberOfPerformedActionPhasesToday();
		boolean alreadySetup = character.getPrePhaseActivityActionCount() == perf;
		DebugUtility.diag("[IPD] handlePrePhase phasing=" + character.getGameObject().getName() + " action=" + action
			+ " loc=" + (loc.clearing != null ? loc.clearing.getDescription() : "?")
			+ " perf=" + perf + " alreadySetup=" + alreadySetup);

		if (!alreadySetup) {
			boolean anyEligible = false;
			for (RealmComponent rc : loc.clearing.getClearingComponents()) {
				if (rc.getGameObject().equals(character.getGameObject())) continue;
				if (!rc.isPlayerControlledLeader()) continue;
				CharacterWrapper cw = new CharacterWrapper(rc.getGameObject());
				if (isEligiblePrePhaseReactor(character, cw, hostPrefs)) {
					DebugUtility.diag("[IPD]   eligible reactor: " + cw.getGameObject().getName());
					anyEligible = true;
				}
			}
			DebugUtility.diag("[IPD] handlePrePhase phasing=" + character.getGameObject().getName() + " anyEligible=" + anyEligible);
			if (anyEligible) {
				character.setPrePhaseActivityActionCount(perf);   // mark the gate opened for this action phase
				character.setNeedsPrePhaseActivityDecision(true);  // show the "Done: Pre-Phase" button on the phasing char
				gameHandler.updateCharacterFramesWithoutMap();
			}
		}

		// GATE: defer while any player-controlled leader in the clearing still has a pending pre-phase decision.
		for (RealmComponent rc : loc.clearing.getClearingComponents()) {
			if (rc.isPlayerControlledLeader() && new CharacterWrapper(rc.getGameObject()).getNeedsPrePhaseActivityDecision()) {
				DebugUtility.diag("[IPD] handlePrePhase -> DEFER (pending: " + rc.getGameObject().getName() + ")");
				return true;
			}
		}
		DebugUtility.diag("[IPD] handlePrePhase -> proceed (no pre-phase pending)");
		return false;
	}

	/**
	 * Reports whether post-phase dialogs from the previous action are still outstanding.
	 * <p>
	 * The action-count match ({@code postPhaseActionCount == actionsPerformedToday}) identifies
	 * the pending window: the count is stamped after the triggering action completes and therefore
	 * equals the current pre-action total only while that action's post-phase is unresolved. Once
	 * all participants dismiss their dialogs and their flags clear, this method returns
	 * {@code false} and the action may proceed.
	 * <p>
	 * Only the phasing character's current clearing is scanned. Post-phase activity from an
	 * earlier clearing is irrelevant once the character has moved on — those participants were
	 * already notified and resolved their dialogs before the character could move.
	 *
	 * @return {@code true} if any player-controlled leader in the current clearing still has an
	 *         unresolved post-phase decision stamped at the current action count, meaning the
	 *         next action must not yet execute; {@code false} if the action may proceed
	 */
	private boolean isPostPhasePending() {
		TileLocation loc = character.getCurrentLocation();
		if (loc == null || !loc.isInClearing()) return false;
		int stamp = character.getPostPhaseActivityActionCount();
		int perf = character.getNumberOfPerformedActionPhasesToday();
		if (stamp != perf) {
			DebugUtility.diag("[IPD] isPostPhasePending char=" + character.getGameObject().getName()
				+ " stamp=" + stamp + " perf=" + perf + " -> false (stamp mismatch)");
			return false;
		}
		for (RealmComponent rc : loc.clearing.getClearingComponents()) {
			if (rc.isPlayerControlledLeader() && new CharacterWrapper(rc.getGameObject()).getNeedsPostPhaseActivityDecision()) {
				DebugUtility.diag("[IPD] isPostPhasePending char=" + character.getGameObject().getName()
					+ " stamp=" + stamp + " perf=" + perf + " -> true (pending: " + rc.getGameObject().getName() + ")");
				return true;
			}
		}
		DebugUtility.diag("[IPD] isPostPhasePending char=" + character.getGameObject().getName()
			+ " stamp=" + stamp + " perf=" + perf + " -> false (no one flagged)");
		return false;
	}

	/**
	 * In-phase dialog gate. When the phasing character (a guide) performs Rest or Alert — or Hide/Spell
	 * with the matching host option enabled — its reacting followers may perform a simultaneous matching
	 * action. This flags each eligible follower once (idempotent via InPhaseActivityActionCount) and
	 * returns true while any follower decision is still pending, parking the guide's row until they finish.
	 * PCT-Flow: step 6.i-ii. See Phasing_Character_Turn_Flow.txt.
	 */
	private boolean handleInPhase() {
		if (character.isMinion()) return false;
		TileLocation loc = character.getCurrentLocation();
		if (loc == null || !loc.isInClearing()) return false;

		ActionId actionId = getActionId();
		HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(gameHandler.getClient().getGameData());
		boolean hideAllowed = actionId == ActionId.Hide && hostPrefs.hasPref(Constants.OPT_FOLLOWERS_SEARCH_DURING_GUIDE_HIDE);
		boolean spellAllowed = actionId == ActionId.Spell && hostPrefs.hasPref(Constants.SR_FOLLOWERS_ENCHANTING_ACTION);
		if (actionId != ActionId.Rest && actionId != ActionId.Alert && !hideAllowed && !spellAllowed) return false;

		int actionPhasesPerformed = character.getNumberOfPerformedActionPhasesToday();
		boolean alreadyOccurred = character.getInPhaseActivityActionCount() == actionPhasesPerformed;

		if (!alreadyOccurred) {
			boolean[] anySet = {false};
			flagInPhaseFollowers(character, actionId, anySet);
			if (anySet[0]) {
				DebugUtility.diag("[IPD] handleInPhase guide=" + character.getGameObject().getName()
					+ " action=" + actionId + " flagged followers, phasesPerformed=" + actionPhasesPerformed);
				character.setInPhaseActivityActionCount(actionPhasesPerformed);
				gameHandler.updateCharacterFramesWithoutMap();
			}
		}

		return anyInPhaseDecisionPending(character);
	}

	private void flagInPhaseFollowers(CharacterWrapper guide, ActionId actionId, boolean[] anySet) {
		// Hide uses only direct followers; Rest/Alert recurse through the full follower tree.
		Iterable<CharacterWrapper> followers = (actionId == ActionId.Hide)
				? guide.getDirectActionFollowers()
				: guide.getActionFollowers();
		for (CharacterWrapper follower : followers) {
			if (!follower.isReacting()) continue;
			if (actionId == ActionId.Rest && follower.getFatiguedChits().isEmpty() && follower.getWoundedChits().isEmpty()) continue;
			follower.setNeedsInPhaseActivityDecision(true);
			follower.setInPhaseActionType(actionId.name());
			anySet[0] = true;
			if (actionId != ActionId.Hide) {
				flagInPhaseFollowers(follower, actionId, anySet);
			}
		}
	}

	private boolean anyInPhaseDecisionPending(CharacterWrapper guide) {
		for (CharacterWrapper follower : guide.getActionFollowers()) {
			if (follower.getNeedsInPhaseActivityDecision()) return true;
			if (anyInPhaseDecisionPending(follower)) return true;
		}
		return false;
	}

	/**
	 * Splits a multi-phase action string at the first comma, making this row execute only the
	 * first phase and queuing the remainder as a continuation row via {@code newAction}.
	 * Sets {@code isActionNeedsFurtherPhases} so the dispatch block is skipped for this row.
	 */
	private void splitMultiPhaseAction() {
		int commaIdx = action.indexOf(',');
		String firstPhase = action.substring(0, commaIdx);
		String restPhases = action.substring(commaIdx + 1);
		action = firstPhase;
		isActionNeedsFurtherPhases = true;
		ActionRow continuation = new ActionRow(turnPanel, character, restPhases, actionTypeCode, isFollowing);
		continuation.isContinuation = true;
		continuation.location = this.location;
		newAction = continuation;
	}

	/**
	 * Releases all active followers at the end of the phasing character's last scheduled action.
	 * Every active follower is stopped in place and removed from the phasing character's follower
	 * list. The followers remain in the same clearing as free individuals but do not participate
	 * in post-phase dialogs — {@link #triggerPostPhase()} is called before this method so the
	 * follower list is still intact when the clearing is scanned, ensuring released followers are
	 * excluded.
	 * <p>
	 * {@link CharacterWrapper#setStopFollowing(boolean)} is called <em>before</em>
	 * {@link CharacterWrapper#removeActionFollower} so the follower's flag is already set when
	 * the monster-summon logic inside {@code removeActionFollower} runs, preserving the standard
	 * stopped-follower summoning behavior. The snapshot returned by
	 * {@link CharacterWrapper#getActionFollowers()} is safe to iterate while the underlying list
	 * is mutated by each {@code removeActionFollower} call.
	 */
	// PCT-Flow: step 15 — forms Batch-NLF-End (remaining followers released at the guide's day's end).
	// See Phasing_Character_Turn_Flow.txt.
	// Package-visible: called from RealmTurnPanel.updateControls()'s post-phase-resolution watcher,
	// not just from process() — see the comment at the process() call site for why this is deferred.
	void releaseLastPhaseFollowers() {
		if (newAction != null) { DebugUtility.diag("[IPD] releaseLastPhaseFollowers SKIP (continuation pending)"); return; }
		if (turnPanel.hasPendingActionsAfterCurrent()) { DebugUtility.diag("[IPD] releaseLastPhaseFollowers SKIP (more actions pending)"); return; }
		// actionPhasesPerformedNow is already post-increment here (addActionPhasePerformedToday() ran
		// earlier in this same process() call, before triggerPostPhase()/this method) — this is the SAME
		// value processReleasedFollowerBatch() will use moments later in this same call, no adjustment
		// needed (contrast with the ditch/voluntary-stop stamp sites, which run during the pre-phase
		// window BEFORE that increment and must stamp with +1 to predict it).
		int actionPhasesPerformedNow = character.getNumberOfPerformedActionPhasesToday();
		for (CharacterWrapper follower : character.getActionFollowers()) {
			DebugUtility.diag("[IPD] releaseLastPhaseFollowers releasing " + follower.getGameObject().getName() + " from " + character.getGameObject().getName());
			// Stamp also lets the guide's post-phase block dialog (built after this release, when
			// getActionFollowers() is already empty) still recognize this char as a just-released
			// follower for this action and exclude them from the guide's block candidates.
			follower.markReleasedFromGuide(character, actionPhasesPerformedNow);
			// Suppress removeActionFollower()'s own internal per-follower summon check (pass null dice) —
			// processReleasedFollowerBatch() performs ONE shared summon check for the whole batch instead.
			character.removeActionFollower(follower, null, null);
		}
	}

	/**
	 * Notifies qualifying individuals in the phasing character's current clearing that
	 * post-phase activities are available after the action just completed.
	 * <p>
	 * Post-phase fires after every action phase. On the final phase of the day it is called
	 * <em>before</em> {@link #releaseLastPhaseFollowers()}, so {@code character.getActionFollowers()}
	 * still contains those followers when the clearing is scanned — ensuring they are excluded
	 * from post-phase participants before being released.
	 * <p>
	 * In 3rd-edition case ({@code FE_PHASE_END_PLAYING_COLOR_CHIT} OFF), followers of <em>any</em>
	 * guide are excluded from post-phase — they have no independent post-phase reactions while
	 * following (pre-phase reactions via {@code isReacting()} still apply normally).
	 * Followers who voluntarily stopped during pre-phase are already off every guide's follower
	 * list and are eligible as independent individuals.
	 * <p>
	 * In 1st-edition case ({@code FE_PHASE_END_PLAYING_COLOR_CHIT} ON), no characters are
	 * excluded by follower status — all characters in the clearing (including followers of any
	 * guide) who have Reactions ON and hold color chits are eligible for the phase-end
	 * color-chit dialog.
	 * <p>
	 * The clearing is scanned once to collect two things simultaneously: the list of eligible
	 * non-following player-controlled leaders, and whether any unhired, non-mist-like monsters
	 * are present. A character qualifies as a post-phase participant if all of the following
	 * are true:
	 * <ul>
	 *   <li>They are not an active follower of the phasing character.</li>
	 *   <li>They have Reacting ON ({@code isReacting()}).</li>
	 *   <li>If they are the <em>phasing</em> character: at least one other individual in the
	 *       clearing is detectable, or unhired monsters are present.</li>
	 *   <li>If they are a <em>non-phasing</em> character: they can detect the phasing character
	 *       (phasing character is not hidden, or this observer has found hidden enemies today
	 *       via {@code foundHiddenEnemy()}).</li>
	 * </ul>
	 * When at least one participant is found, the post-phase action count is stamped (preventing
	 * re-triggering via {@link #isPostPhasePending()}), each participant's
	 * {@code NeedsPostPhaseActivityDecision} flag is set, and
	 * {@code updateCharacterFramesWithoutMap()} is called so each participant's CharacterFrame
	 * auto-shows the dialog via {@code SwingUtilities.invokeLater}.
	 */
	private void triggerPostPhase() {
		triggerPostPhaseFor(character, gameHandler);
	}
	// Single definition of "is anyone still awaiting a post-phase decision in this clearing" — used by
	// RealmTurnPanel.isAwaitingPostPhaseDecision(), the gate that must clear before
	// processReleasedFollowerBatch() may mark any released follower Done. Scoped to one clearing
	// because getPostPhaseParticipants() (which sets this flag) only ever flags characters physically
	// sharing the phasing character's own clearing — there is exactly one phasing character at a time,
	// so this is the complete set of pending decisions relevant to that phase.
	static boolean isAnyoneAwaitingPostPhaseDecisionAt(TileLocation loc) {
		if (loc == null || !loc.isInClearing()) return false;
		for (RealmComponent rc : loc.clearing.getClearingComponents()) {
			if (rc.isPlayerControlledLeader() && new CharacterWrapper(rc.getGameObject()).getNeedsPostPhaseActivityDecision()) {
				return true;
			}
		}
		return false;
	}
	// PCT-Flow: step 7 — distributes phase-end dialogs to all qualifying PC/NPC participants sharing
	// the phasing character's clearing. See Phasing_Character_Turn_Flow.txt.
	// Extracted so it can be invoked for a character outside their own ActionRow's normal
	// process() flow — e.g. a follower force-completed immediately upon release (ditch, voluntary
	// stop, or the guide's end-of-day release), via ActionRow.processReleasedFollowerBatch().
	// Reads only the two parameters — no other ActionRow instance state.
	static void triggerPostPhaseFor(CharacterWrapper character, RealmGameHandler gameHandler) {
		if (character.isMinion()) return;

		int actionPhasesPerformedNow = character.getNumberOfPerformedActionPhasesToday();
		if (character.getPostPhaseActivityActionCount() == actionPhasesPerformedNow) return;

		TileLocation loc = character.getCurrentLocation();
		if (loc == null || !loc.isInClearing()) {
			// Out of a clearing - mid-flight, having "flown to tile". There is no clearing to gather
			// post-phase participants from, so step 7 is trivially complete for this phase with an
			// empty set. Stamp anyway and return: the stamp means "step 7 has RUN for this phase", not
			// "participants exist" (see the unconditional-stamp note below), and it is the only thing
			// RealmTurnPanel.isAwaitingPostPhaseDecision() consults for non-minions. Returning without
			// stamping used to hold that gate shut for the whole airborne stretch, which in turn held
			// the released-follower batch: a follower dropped on a guide's first FLY had its EOCTMS
			// deferred until the guide next landed in a clearing (observed: dropped phase 1, fired at
			// the phase-4 Hide), instead of at the end of the phase it was dropped in per step 10.a.
			// The batch's own EOCTMS fires in the FOLLOWERS' clearing (step 10.a.i), which is perfectly
			// well-defined while the guide is airborne - so there is no reason to wait for a landing.
			character.setPostPhaseActivityActionCount(actionPhasesPerformedNow);
			return;
		}

		ArrayList<CharacterWrapper> postPhaseParticipants = getPostPhaseParticipants(character, gameHandler, loc);

		StringBuilder dbg = new StringBuilder();
		for (CharacterWrapper cw : postPhaseParticipants) dbg.append(cw.getGameObject().getName()).append(",");
		DebugUtility.diag("[IPD] triggerPostPhase phasing=" + character.getGameObject().getName()
			+ " loc=" + (loc.clearing != null ? loc.clearing.getDescription() : "?")
			+ " participants=[" + dbg + "]");

		// PCT-Flow: stamp UNCONDITIONALLY (not just when participants is non-empty) — this is the only
		// signal RealmTurnPanel.isAwaitingPostPhaseDecision() has for "has step 7 (distribute) even run
		// yet for this phase," as distinct from "it ran and nobody qualified." An intermediate
		// gameHandler.updateCharacterFramesWithoutMap() call earlier in ActionRow.process()'s
		// post-dispatch bookkeeping (before this method is reached) can trigger a synchronous
		// re-entrant updateControls() call — if the stamp were only set on the non-empty branch, that
		// re-entrant call would see nobody flagged (because this method genuinely hasn't run yet for
		// this phase) and wrongly conclude post-phase was already clear, letting a released-follower
		// batch's EOCTMS fire before this phase's own post-phase distribution ever happened. See
		// Phasing_Character_Turn_Flow.txt.
		character.setPostPhaseActivityActionCount(actionPhasesPerformedNow);
		if (!postPhaseParticipants.isEmpty()) {
			for (CharacterWrapper cw : postPhaseParticipants) {
				cw.setNeedsPostPhaseActivityDecision(true);
			}
			gameHandler.updateCharacterFramesWithoutMap();
		}
	}

	/**
	 * Performs the subset of {@code RealmTurnPanel.turnDone()}'s end-of-turn bookkeeping that is pure
	 * shared-GameData and doesn't require that character's own UI (mainFrame/CharacterFrame), so it's
	 * safe to run from any client — specifically the guide's, inside {@link #processReleasedFollowerBatch}.
	 * A released follower recorded exactly one action (Follow) all day, so the UI-dependent parts of
	 * turnDone() (rebuilding actionRows into current actions, heavy-inventory warnings, the EOCTMS
	 * dialog — already handled once for the whole batch by the caller) don't apply; zeroing playOrder
	 * is the one step that matters, since it's what takes this character out of turn rotation for good.
	 */
	private static void completeFollowerTurnDataOnly(CharacterWrapper follower, RealmGameHandler gameHandler) {
		follower.setCombatPlayOrder(gameHandler.getGame().getNextDayTurnCount());
		// NOTE: this is a no-op and cannot be made to work here.  clearingPlot is a transient field,
		// so it only exists on the instance that built it - the follower's own CharacterFrame wrapper,
		// on the follower's own client.  We are on the guide's client holding a throwaway wrapper.
		// The invariant is enforced instead in CharacterWrapper.getPlannedLocation() and
		// CharacterFrame.toFront(); left here because it documents the intent.
		follower.resetClearingPlot();
		TileLocation loc = follower.getCurrentLocation();
		if (loc != null) {
			loc.energizeItems();
		}
		follower.expireTemporaryPotions();
		follower.distributeMonsterControlInCurrentClearing();
		DebugUtility.diag("[IPD] OFFICIAL TURN END char=" + follower.getGameObject().getName()
			+ " via completeFollowerTurnDataOnly (batch release)");
		follower.setPlayOrder(0);
		follower.setLastPlayer(false);
		follower.setLastPreemptivePlayer(false);
	}

	/**
	 * Processes followers released (ditched, voluntarily stopped, or released at the guide's day's
	 * end) during THIS specific action phase of {@code guide}. Called every phase, alongside
	 * {@link #triggerPostPhase()}. Per the Magic Realm rule confirmed by the user: everyone released
	 * during ONE guide phase's pre-phase window (or released together at the guide's day's end) forms
	 * ONE set — each is individually completed, but the whole set shares exactly ONE monster-summoning
	 * check, not one per character.
	 * <p>
	 * Batch membership is found via the {@code RELEASE_BATCH_GUIDE_ID}/{@code JUST_RELEASED_FOLLOWER_ACTION_COUNT}
	 * stamp pair set by the three release call sites (ditch: {@code RealmTurnPanel.doAbandonActionFollowers}/
	 * {@code abandonFollowerChain}; voluntary stop: the {@code stopFollowingCheckbox} cleanup in
	 * {@code RealmTurnPanel.playNext()}/{@code CharacterFrame.cascadeStopFollowing}; day's end:
	 * {@link #releaseLastPhaseFollowers()}).
	 * <p>
	 * The stamped phase is a lower bound, NOT an equality test: every set stamped at or before the
	 * guide's current phase count is processed, oldest first, one {@link #processOneReleasedFollowerBatch}
	 * call each. Matching on equality alone stranded followers permanently whenever the guide advanced
	 * a phase before a qualifying tick landed - see the catch-up comment in the body for the
	 * game-9093 case that exposed it. Sets stamped AHEAD of the count are this phase's own
	 * pre-increment stamps and are correctly left for the next call.
	 * <p>
	 * This method runs on the GUIDE's own client (inside their {@code ActionRow.process()}), so it
	 * only performs pure shared-GameData operations — the single summon check,
	 * {@link #triggerPostPhaseFor}, and {@link #completeFollowerTurnDataOnly}. It cannot safely call
	 * the UI-touching parts of {@code RealmTurnPanel.turnDone()} (dialogs, action-row rebuilding) for a
	 * released follower controlled by a different player, since those reference that character's OWN
	 * {@code CharacterFrame}. It doesn't need to: a released follower has recorded exactly one action
	 * (Follow) all day, so the only bookkeeping that matters is the data-only subset — critically,
	 * zeroing {@code playOrder} — which {@link #completeFollowerTurnDataOnly} performs directly here.
	 * Zeroing playOrder immediately also means the follower's own {@code RealmTurnPanel}/"Your Turn"
	 * tab is never created for them at all ({@code isPlayingTurn()} requires playOrder==1), which is
	 * both the correct UX (no manual interaction needed) and avoids an earlier bug where deferring this
	 * to a flag polled by the follower's own client raced their tab's construction: the flag could fire
	 * (and get consumed) before {@code turnPanel} existed, permanently stranding them.
	 * <p>
	 * Each released follower's own release stamp ({@code JUST_RELEASED_FOLLOWER_ACTION_COUNT} +
	 * {@code RELEASE_BATCH_GUIDE_ID}) is cleared once processed here, rather than relying on a
	 * guide-level "already handled this phase number" guard — the guide's day's-end release and a
	 * mid-day pre-phase-stop batch can both legitimately stamp the SAME phase number (the day's-end
	 * release always uses the day's final phase count, which a stop-following batch during that same
	 * final phase's pre-phase window also predicts), and a coarse per-phase guard would silently skip
	 * the second, later batch as "already processed" even though its members were never queried.
	 * <p>
	 * Deliberately does NOT run its own separate post-phase eligibility check per released follower.
	 * {@link #getPostPhaseParticipants} already excludes only CURRENT followers of any guide — once a
	 * batch member's follower status is updated (which happens during phase-start, before dispatch),
	 * they simply fall out of that exclusion set and become an ordinary non-follower candidate in the
	 * guide's own, single, already-existing post-phase check. A separate per-follower trigger call
	 * would ask a different, spec-uncalled-for question ("can others block THIS follower, as if they
	 * themselves had just acted") and races the guide's own check instead of being part of it — this
	 * is what caused an early version of this method to fire a follower's EOCTMS while the guide's own
	 * block decision about that very follower was still an open, unresolved dialog. The caller
	 * (RealmTurnPanel.updateControls()) already gates this whole method behind
	 * {@code !isAwaitingPostPhaseDecision()} — the guide's own post-phase settling — which is
	 * sufficient on its own.
	 * <p>
	 * PCT-Flow: steps 9-10 — merges Batch-NLF-PC-Pre + Batch-NLF-NPC-Pre + Batch-NLF-In into
	 * Batch-NLF-1 (via the shared guide+phase stamp query below), marks each Done, and fires ONE
	 * shared EOCTMS. Also reused for Batch-NLF-End (steps 15-17) via releaseLastPhaseFollowers()'s
	 * stamp. See Phasing_Character_Turn_Flow.txt.
	 * @param batchLabel the PCT-Flow batch name for this call site — "Batch-NLF-1" when called from
	 * RealmTurnPanel.updateControls()'s mid-day polling gate, "Batch-NLF-End" when called from
	 * turnDone() right after releaseLastPhaseFollowers(). Purely cosmetic (logging/diagnostic dialog
	 * text) — the query/merge logic itself doesn't need to know which one it is.
	 */
	static void processReleasedFollowerBatch(CharacterWrapper guide, RealmGameHandler gameHandler, String batchLabel) {
		int actionPhasesPerformedNow = guide.getNumberOfPerformedActionPhasesToday();

		GamePool pool = new GamePool(guide.getGameObject().getGameData().getGameObjects());
		ArrayList<String> keyVals = new ArrayList<>();
		keyVals.add(CharacterWrapper.RELEASE_BATCH_GUIDE_ID + "=" + guide.getGameObject().getStringId());
		ArrayList<GameObject> pendingForGuide = pool.find(keyVals);

		// Deliberately queries on the guide id ALONE and then buckets by stamped phase, rather than
		// asking for JUST_RELEASED_FOLLOWER_ACTION_COUNT == the guide's current count as this used to.
		// That exact-equality match was a latent stranding bug: the stamp is a fixed number but the
		// guide's phase count only moves forward, so if no qualifying tick landed while the two were
		// equal, the batch could never match again and its members were never completed at all - their
		// playOrder stayed non-zero and the day could not end. Observed in game-9093: a Magician
		// following a Giant Bat was dropped on the bat's first FLY (stamped phase 1), the bat then flew
		// twice more and hid twice (count 5), and the Magician was stranded permanently. turnDone()'s
		// Batch-NLF-End call could not rescue him either, since it queries the current count too.
		// Anything stamped at or before the current count is now processed, oldest batch first.
		TreeMap<Integer,ArrayList<GameObject>> readyByPhase = new TreeMap<>();
		for (GameObject go : pendingForGuide) {
			int stampedPhase = new CharacterWrapper(go).getJustReleasedFollowerActionCount();
			if (stampedPhase > actionPhasesPerformedNow) {
				// This phase's own pre-increment stamp (markReleasedFromGuide's +1 convention) - the
				// dispatch that created it hasn't finished, so it is genuinely not ready yet.
				continue;
			}
			readyByPhase.computeIfAbsent(stampedPhase, k -> new ArrayList<>()).add(go);
		}

		if (readyByPhase.isEmpty()) {
			DebugUtility.diag("[IPD] processReleasedFollowerBatch guide=" + guide.getGameObject().getName()
				+ " phase=" + actionPhasesPerformedNow + " " + batchLabel + " -> no released followers ready"
				+ (pendingForGuide.isEmpty() ? "" : " (" + pendingForGuide.size() + " stamped ahead of this phase)"));
			return;
		}

		// One call per stamped phase, so each release set keeps its own single shared summon check
		// rather than several sets collapsing into one roll. Same-phase members still share one check,
		// which is the rule this batching exists to implement.
		for (Map.Entry<Integer,ArrayList<GameObject>> entry : readyByPhase.entrySet()) {
			if (entry.getKey().intValue() != actionPhasesPerformedNow) {
				DebugUtility.diag("[IPD] processReleasedFollowerBatch guide=" + guide.getGameObject().getName()
					+ " CATCH-UP: processing stale batch stamped phase=" + entry.getKey()
					+ " while guide is at phase=" + actionPhasesPerformedNow + " " + batchLabel);
			}
			processOneReleasedFollowerBatch(guide, gameHandler, batchLabel, entry.getKey().intValue(), entry.getValue());
		}
	}

	/**
	 * Completes ONE release set - every follower stamped with the same guide and the same phase - and
	 * fires the single shared monster-summoning check that set is entitled to. Split out of
	 * {@link #processReleasedFollowerBatch} so that method can process more than one set per call when
	 * an earlier set was missed; see the catch-up note there. All the cross-client safety reasoning in
	 * that method's javadoc applies here unchanged, since this is where its body now lives.
	 */
	private static void processOneReleasedFollowerBatch(CharacterWrapper guide, RealmGameHandler gameHandler,
			String batchLabel, int actionPhasesPerformedNow, ArrayList<GameObject> batchGameObjects) {
		StringBuilder names = new StringBuilder();
		for (GameObject go : batchGameObjects) names.append(go.getName()).append(",");
		DebugUtility.diag("[IPD] processReleasedFollowerBatch guide=" + guide.getGameObject().getName()
			+ " phase=" + actionPhasesPerformedNow + " " + batchLabel + "=[" + names + "] size=" + batchGameObjects.size());

		CharacterWrapper representative = null;
		for (GameObject go : batchGameObjects) {
			CharacterWrapper released = new CharacterWrapper(go);
			if (representative == null) representative = released;
			DebugUtility.diag("[IPD] processReleasedFollowerBatch completing " + released.getGameObject().getName()
				+ " loc=" + released.getCurrentLocation());
			completeFollowerTurnDataOnly(released, gameHandler);
			// Consume this follower's release stamp now that they're fully processed, so a later batch
			// stamped with the same phase number (see class-level note above) isn't masked by them.
			released.clearReleaseBatchStamp();
			// Remove the follower from the guide's actionFollowers list so the playNext() defensive
			// stamp guard (RealmTurnPanel.playNext() ~line 1067) cannot re-stamp them on the same
			// phase after the stamp was just cleared here, which would cause a second batch fire.
			// Pass null dice to suppress removeActionFollower()'s per-follower EOCTMS — the shared
			// summon below handles that for the whole batch. Same null-dice convention as the
			// ditch/move paths (ActionRow lines ~2378, ~2386) that already call removeActionFollower.
			guide.removeActionFollower(released, null, null);
		}

		// Single shared summon check for the whole batch — pure shared-data operation, safe cross-client.
		// Clear noSummon on the representative: followers that weren't the "first" in the group have
		// _no_sum_=true (see CharacterWrapper.NO_SUMMON) to suppress their individual EOCTMS summon,
		// but the whole batch is entitled to exactly ONE summon here, so the representative must not
		// be blocked by that flag.
		HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(gameHandler.getClient().getGameData());
		representative.setNoSummon(false);
		DieRoller monsterDieRoller = gameHandler.getGame().getMonsterDie();
		DieRoller nativeDieRoller = gameHandler.getGame().getNativeDie();
		ArrayList<GameObject> summoned = new ArrayList<>();
		SetupCardUtility.summonMonsters(hostPrefs, summoned, representative, monsterDieRoller, nativeDieRoller);

		// TEMP-EOCTMS-DEBUG: batched diagnostic trace — fires ONCE for the whole released-follower
		// batch (not once per character), confirming the rule "collectively trigger just one EOCTMS."
		// Both the [IPD] line and the modal dialog are gated on the "Enable Diagnostics" host option
		// (DebugUtility.DIAGNOSTICS).
		// Remove once this testing pass is complete — grep TEMP-EOCTMS-DEBUG to find all pieces.
		StringBuilder eoctms = new StringBuilder();
		eoctms.append("Guide: ").append(guide.getGameObject().getName()).append("\n");
		eoctms.append(batchLabel).append(" (").append(batchGameObjects.size()).append("): ").append(names).append("\n");
		eoctms.append("Representative for summon: ").append(representative.getGameObject().getName()).append("\n");
		eoctms.append("Location: ").append(representative.getCurrentLocation()).append("\n");
		eoctms.append("Monster die: ").append(monsterDieRoller.getValue(0)).append("\n");
		eoctms.append("Native die: ").append(nativeDieRoller != null ? String.valueOf(nativeDieRoller.getValue(0)) : "(n/a)").append("\n");
		eoctms.append("Summoned: ").append(summoned.isEmpty() ? "(none)" : summoned.stream().map(GameObject::getName).collect(java.util.stream.Collectors.joining(", ")));
		DebugUtility.diag("[IPD] processReleasedFollowerBatch SHARED SUMMON " + eoctms.toString().replace("\n", " | "));
		if (DebugUtility.isDiagnostics()) {
			JOptionPane.showMessageDialog(gameHandler.getMainFrame(), eoctms.toString(), "EOCTMS Diagnostic (" + batchLabel + ")", JOptionPane.INFORMATION_MESSAGE);
		}

		gameHandler.updateCharacterFramesWithoutMap();
	}

	/**
	 * Computes who would currently qualify for a post-phase decision in {@code loc} — a pure
	 * query, identical to the eligibility rules {@link #triggerPostPhase()} uses to decide who to
	 * notify, but without setting any flags. Callers must first confirm {@code loc.isInClearing()}.
	 * <p>
	 * Besides {@link #triggerPostPhase()} itself, this is used by {@link #doRestAction()} to decide
	 * whether a stacked Rest (count {@literal >} 1, built up in
	 * {@code RealmTurnPanel.initActionRow()}) must be resolved one phase at a time — pausing after
	 * each individual rest so a qualifying reactor gets their post-phase decision before the next
	 * rest proceeds — instead of resolving the whole stack in one {@code ChitRestManager} dialog.
	 * <p>
	 * PCT-Flow: this is why steps 2.i.a.I / 5.a / 6.iv-vi's "can now block or be blocked" note requires
	 * no separate code — the exclusion set below only ever contains CURRENT followers (via
	 * getActionFollowers()), so a Batch-NLF-* member who's already had markReleasedFromGuide() +
	 * removeActionFollower() applied simply isn't excluded here anymore, and is picked up as an
	 * ordinary non-follower candidate in the guide's own single step-7 check. See
	 * Phasing_Character_Turn_Flow.txt.
	 */
	private static ArrayList<CharacterWrapper> getPostPhaseParticipants(CharacterWrapper character, RealmGameHandler gameHandler, TileLocation loc) {
		// Build the follower exclusion set.
		//
		// In 3rd-edition case (FE_PHASE_END_PLAYING_COLOR_CHIT OFF), followers of ANY guide are
		// excluded from post-phase entirely — they are operating under their guide's turn and have
		// no independent inter-phase reactions until they stop following.
		//
		// In 1st-edition case (FE_PHASE_END_PLAYING_COLOR_CHIT ON), followers may play color chits
		// at phase-end, so we restrict exclusion only to the phasing character's active followers
		// (same rule as before this change — voluntarily-stopped followers are already off the list).
		//
		// willBeBlocked() skips hidden characters, so monster presence is checked directly —
		// a hidden character can still elect to react to monsters even though monsters won't block them.
		HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(gameHandler.getClient().getGameData());
		boolean colorChitPostPhase = hostPrefs.hasPref(Constants.FE_PHASE_END_PLAYING_COLOR_CHIT);

		Set<GameObject> excludedFollowers = new HashSet<>();
		if (!colorChitPostPhase) {
			// 3rd edition: exclude followers of ANY guide — they have no independent post-phase reactions.
			for (GameObject living : RealmUtility.getLivingCharacters(gameHandler.getClient().getGameData())) {
				for (CharacterWrapper f : new CharacterWrapper(living).getActionFollowers()) {
					excludedFollowers.add(f.getGameObject());
				}
			}
		}

		// Collect player characters eligible for post-phase (not excluded as active followers)
		// and note whether any unhired, non-mist-like monsters are present in the clearing.
		DebugUtility.diag("[IPD] RAW clearing contents for " + character.getGameObject().getName() + " @ " + (loc.clearing != null ? loc.clearing.getDescription() : "?") + ":");
		for (RealmComponent rc : loc.clearing.getClearingComponents()) {
			boolean excl = excludedFollowers.contains(rc.getGameObject());
			DebugUtility.diag("[IPD]   comp=" + rc.getGameObject().getName()
				+ " playerLeader=" + rc.isPlayerControlledLeader()
				+ " owner=" + (rc.getOwner() != null ? rc.getOwner().getGameObject().getName() : "null")
				+ " hasNameKey=" + rc.getGameObject().hasAttribute(CharacterWrapper.PLAYER_BLOCK, CharacterWrapper.NAME_KEY)
				+ " inExcludedFollowers=" + excl
				+ " isMonster=" + (rc instanceof MonsterChitComponent));
		}
		ArrayList<CharacterWrapper> nonFollowers = new ArrayList<>();
		boolean monstersPresent = false;
		for (RealmComponent rc : loc.clearing.getClearingComponents()) {
			if (rc.isPlayerControlledLeader()) {
				// Underling hirelings (owned but no player name) always follow their guide — never independent post-phase participants.
				// NAME_KEY lives in PLAYER_BLOCK, not the "this" block, so must use hasAttribute(PLAYER_BLOCK, NAME_KEY):
				// hasThisAttribute(NAME_KEY) always returns false for real player characters and would wrongly skip them all.
				if (rc.getOwner() != null && !rc.getGameObject().hasAttribute(CharacterWrapper.PLAYER_BLOCK, CharacterWrapper.NAME_KEY)) continue;
				CharacterWrapper cw = new CharacterWrapper(rc.getGameObject());
				if (!excludedFollowers.contains(cw.getGameObject())) {
					nonFollowers.add(cw);
				}
			} else if (rc instanceof MonsterChitComponent && rc.getOwner() == null && !rc.isMistLike()) {
				monstersPresent = true;
			}
		}

		boolean phasingCharHidden = character.isHidden();
		boolean smallHouseRule = hostPrefs.hasPref(Constants.HOUSE3_SMALL_MONSTERS);
		// Whether the phasing character can legally be blocked (blockee guards).
		// Small monsters being unblockable is NOT a house rule; HOUSE3_SMALL_MONSTERS only
		// prevents small monsters from being blockers, not from being blocked.
		boolean phasingCharBlockable = !character.isMistLike()
			&& !character.isSleep()
			&& !character.getGameObject().hasThisAttribute(Constants.MEDITATE_NO_BLOCKING)
			&& !character.getGameObject().hasThisAttribute(Constants.BLINDING_LIGHT);

		// Count others that the phasing char could actually block — mirrors isValidBlockTarget() guards.
		// Misted chars are detectable but not blockable, so counting them would cause a blank dialog.
		boolean phasingIgnoresMist = character.getGameObject().hasThisAttribute(Constants.IGNORE_MIST_LIKE);
		int detectableOthers = 0;
		for (CharacterWrapper other : nonFollowers) {
			if (other.getGameObject().equals(character.getGameObject())) continue;
			if (other.isMistLike() && !phasingIgnoresMist) continue;
			if (other.isSleep() || other.isBlocked()) continue;
			if (other.getGameObject().hasThisAttribute(Constants.BLINDING_LIGHT)) continue;
			if (other.getGameObject().hasThisAttribute(Constants.MEDITATE_NO_BLOCKING)) continue;
			if (!other.isHidden() || character.foundHiddenEnemy(other.getGameObject())) {
				detectableOthers++;
			}
		}

		// Determine who participates in post-phase: the phasing char (if they can block detectable
		// others or monsters) and non-followers who can block the phasing char or play color chits.
		ArrayList<CharacterWrapper> phasingFollowers = character.getActionFollowers();
		DebugUtility.diag("[IPD] getPostPhaseParticipants phasing=" + character.getGameObject().getName()
			+ " phasingHidden=" + phasingCharHidden + " phasingBlockable=" + phasingCharBlockable
			+ " detectableOthers=" + detectableOthers + " monstersPresent=" + monstersPresent
			+ " nonFollowersInClearing=" + nonFollowers.size() + " excludedFollowers=" + excludedFollowers.size());
		ArrayList<CharacterWrapper> postPhaseParticipants = new ArrayList<>();
		for (CharacterWrapper cw : nonFollowers) {
			if (!cw.isReacting()) {
				DebugUtility.diag("[IPD]   " + cw.getGameObject().getName() + " SKIP (not reacting)");
				continue;
			}

			boolean isPhasingChar = cw.getGameObject().equals(character.getGameObject());
			if (isPhasingChar) {
				// Phasing char qualifies only if they can also block (blocker guards).
				boolean phasingCanBlock = !cw.isMistLike() && !cw.isSleep()
					&& !cw.getGameObject().hasThisAttribute(Constants.MEDITATE_NO_BLOCKING)
					&& !cw.isMinion()
					&& !(cw.isSmall() && smallHouseRule);
				boolean qualifies = phasingCanBlock && (detectableOthers >= 1 || monstersPresent);
				DebugUtility.diag("[IPD]   " + cw.getGameObject().getName() + " (PHASING) canBlock=" + phasingCanBlock
					+ " detectableOthers=" + detectableOthers + " monsters=" + monstersPresent + " -> " + (qualifies ? "PARTICIPANT" : "no"));
				if (qualifies) {
					postPhaseParticipants.add(cw);
				}
			} else {
				boolean isFollower = phasingFollowers.stream()
					.anyMatch(f -> f.getGameObject().equals(cw.getGameObject()));
				boolean canDetectPhasing = !phasingCharHidden || cw.foundHiddenEnemy(character.getGameObject());
				boolean blockerCanBlock = !cw.isMistLike() && !cw.isSleep()
					&& !cw.getGameObject().hasThisAttribute(Constants.MEDITATE_NO_BLOCKING)
					&& !cw.isMinion()
					&& !(cw.isSmall() && smallHouseRule);
				boolean ignoreMist = cw.getGameObject().hasThisAttribute(Constants.IGNORE_MIST_LIKE);
				// Followers of the phasing char cannot block anyone — they move under the guide's turn.
				boolean canBlockPhasing = !isFollower && canDetectPhasing && blockerCanBlock
					&& (phasingCharBlockable || ignoreMist);
				boolean hasColorChitsForPostPhase = colorChitPostPhase && !cw.getColorMagicChits().isEmpty();
				boolean qualifies = canBlockPhasing || hasColorChitsForPostPhase;
				DebugUtility.diag("[IPD]   " + cw.getGameObject().getName() + " isFollower=" + isFollower
					+ " canDetectPhasing=" + canDetectPhasing + " blockerCanBlock=" + blockerCanBlock
					+ " canBlockPhasing=" + canBlockPhasing + " colorChitsPost=" + hasColorChitsForPostPhase
					+ " -> " + (qualifies ? "PARTICIPANT" : "no"));
				if (qualifies) {
					postPhaseParticipants.add(cw);
				}
			}
		}
		return postPhaseParticipants;
	}

	/**
	 * Checks whether this character has become blocked by monsters or (if the SR_NATIVE_BLOCKING
	 * option is on) by unfriendly natives in the current clearing, and if so sets the blocked flag
	 * and runs the appropriate meeting table. Called after each phase completes.
	 */
	public void updateBlocked(HostPrefWrapper hostPrefs) {
		if (!character.isBlocked() && RealmUtility.willBeBlocked(character,isFollowing,true)) {
			character.setBlocked(true);
		}

		
		// SR_NATIVE_BLOCKING option: unfriendly natives in the clearing can block the character.
		// For each such native group, find the highest-ranking leader and run the meeting table.
		if (hostPrefs.hasPref(Constants.SR_NATIVE_BLOCKING) && !character.isBlocked()) {
			ArrayList<RealmComponent> natives = RealmUtility.willBeBlockedByNatives(character,isFollowing);
			
			HashMap<String,Integer> groups = new HashMap<String,Integer>();
			HashMap<String,RealmComponent> groupLeaders = new HashMap<String,RealmComponent>();
			if (natives!=null && !natives.isEmpty()) {
				for (RealmComponent denizen : natives) {
					String group = RealmUtility.getRelationshipGroupName(denizen.getGameObject());
					boolean unfriendlyOrEnemy = false;
					boolean rovingNative = denizen.getGameObject().hasThisAttribute(Constants.ROVING_NATIVE);
					int relationship = character.getRelationship(RealmUtility.getRelationshipBlockFor(denizen.getGameObject()),group,rovingNative);
					if (relationship < RelationshipType.NEUTRAL) {
						unfriendlyOrEnemy = true;
					}
					if (!groups.containsKey(group) && unfriendlyOrEnemy) {
						groups.put(group, relationship);
					}
					if (unfriendlyOrEnemy) {
						if (!groupLeaders.containsKey(group)) {
							groupLeaders.put(group, denizen);
						}
						else {
							String rankStringLeader = (groupLeaders.get(group)).getGameObject().getThisAttribute("rank");
							int rankLeader = "HQ".equals(rankStringLeader)?Integer.valueOf(0):Integer.parseInt(rankStringLeader);
							String rankStringDenizen = denizen.getGameObject().getThisAttribute("rank");
							int rankDenizen = "HQ".equals(rankStringDenizen)?Integer.valueOf(0):Integer.parseInt(rankStringDenizen);					
							if (rankDenizen < rankLeader) {
								groupLeaders.put(group, denizen);						
							}
						}
					}
				}
			}
			
			// For each unfriendly native group that would block, run the meeting table immediately.
			// Foresight is disabled (false) since this is a forced encounter, not a planned action.
			if (!groups.isEmpty()) {
				for (String group : groups.keySet()) {
					ActionRow newAction = new ActionRow(turnPanel,character,Meeting.createMeetingTable(
							gameHandler.getMainFrame(),
							character,
							character.getCurrentLocation(),
							groupLeaders.get(group),
							null,
							null,
							groups.get(group)),isFollowing);
					newAction.handleTable(false);
				}
			}
		}
	}

	/**
	 * Returns {@code true} if this character will be affected by end-of-phase updates:
	 * storm fatigue, Flowers of Rest, or monster blocking. Used to decide whether the
	 * turn panel needs to refresh after the phase completes.
	 */
	public boolean willHavePostPhaseUpdates() {
		boolean sleepable = !character.getFatiguedChits().isEmpty() || !character.getWoundedChits().isEmpty();
		return willBeAffectedByStorm()
			|| (TreasureUtility.getSleepObject(character.getCurrentLocation())!=null && sleepable)
			|| RealmUtility.willBeBlocked(character,isFollowing,false);
	}

	/**
	 * Returns {@code true} if the character is in an exposed stormy clearing (not a cave, not
	 * sheltered by a dwelling) and has not yet been stormed this phase.
	 */
	public boolean willBeAffectedByStorm() {
		if (!character.getStormed()) {
			TileLocation current = character.getCurrentLocation();
			if (current.isInClearing()
					&& (current.tile.getGameObject().hasThisAttribute(Constants.SP_STORMY) || current.tile.getGameObject().hasThisAttribute(Constants.EVENT_VIOLENT_STORM))
					&& !current.clearing.isCave()
					&& !current.clearing.holdsDwellingWithShelter()) {
				// Ended a phase in a stormy clearing, and haven't been affected yet, so...
				return true;
			}
		}
		return false;
	}

	/**
	 * Broadcasts the completed action result to the game log. Secret keys embedded in the result
	 * (e.g. treasure names) are stripped for the broadcast and then restored as the full secret
	 * key in the local result string.
	 */
	public void logAction() {
		if (completed) {
			DayAction da = CharacterWrapper.getActionForString(action);
			String actionName = da==null?"":da.getName();
			gameHandler.broadcast(character.getGameObject().getName(),actionName+" - "+getNonsecretKey(result));

			// Now that the non-secret portion has been logged, we can convert the result fully to the secret key.
			result = getSecretKey(result);
		}
	}

	/**
	 * The string coming in may have a secret key in it that looks like:
	 * 
	 *   ##Treasure|Deft Gloves##
	 * 
	 * See Loot.characterFindsItem
	 */
	private static String[] breakOutKeys(String in) {
		String[] ret = null;
		if (in==null) return null;
		int start = in.indexOf("##");
		if (start>=0) {
			int end = in.indexOf("##",start+1);
			if (end>=0) {
				int mid = in.indexOf('|');
				if (mid>=0 && mid>start && mid<end) {
					ret = new String[2];
					String front = in.substring(0,start);
					String back = in.substring(end+2);
					ret[0] = front + in.substring(start+2,mid) + back;
					ret[1] = front + in.substring(mid+1,end) + back;
				}
			}
		}
		return ret;
	}

	/**
	 * This is the secret portion of the string.  In the example above, this would return "Deft Gloves".
	 */
	private static String getSecretKey(String in) {
		String[] ret = breakOutKeys(in);
		if (ret!=null) {
			return ret[1];
		}
		return in;
	}

	/**
	 * This is the nonsecret portion of the string.  In the example above, this would return "Treasure".
	 */
	private static String getNonsecretKey(String in) {
		String[] ret = breakOutKeys(in);
		if (ret!=null) {
			return ret[0];
		}
		return in;
	}

	public void checkSleep() {
		// Find other characters in the clearing, and put them to sleep too
		TileLocation tl = character.getCurrentLocation();
		if (tl!=null && tl.isInClearing()) {
			for (CharacterWrapper testCharacter:ClearingUtility.getCharactersInClearing(tl)) {
				checkSleep(testCharacter);
			}
		}
	}

	private void checkSleep(CharacterWrapper testCharacter) {
		if (!testCharacter.isSleep()) {
			GameObject sleepObject = getSleepObject(testCharacter);
			if (sleepObject!=null) {
				RealmComponent rc = RealmComponent.getRealmComponent(sleepObject);
				if (rc.isTreasure()) {
					TreasureCardComponent treasure = (TreasureCardComponent)rc;
					if (!treasure.isFaceUp()) {
						treasure.setFaceUp();
					}
				}
				testCharacter.setSleep(true);
				if (testCharacter.isFollowingCharacterPlayingTurn()) {
					// PCT-Flow: step 6.iv-vi (Batch-NLF-In family) — sleep-induced unfollowing. See
					// Phasing_Character_Turn_Flow.txt.
					// checkSleep() is only ever called from within process(), before this phase's
					// addActionPhasePerformedToday() increment — stamp with +1 (same reasoning as the
					// ditch/voluntary-stop sites).
					testCharacter.markReleasedFromGuide(character, character.getNumberOfPerformedActionPhasesToday()+1);
					character.removeActionFollower(testCharacter,null,null);
					JOptionPane.showMessageDialog(
							gameHandler.getMainFrame(),
							"The "+testCharacter.getGameObject().getName()+" has fallen asleep.",
							sleepObject.getName()+" in clearing",JOptionPane.INFORMATION_MESSAGE,rc.getIcon());
				}
				
				int order = testCharacter.getPlayOrder();
				if (order<2) { // Report sleep effect if testCharacter is current turn, or played turn (NOT future turns!)
					JOptionPane.showMessageDialog(
							gameHandler.getMainFrame(),
							"The "+testCharacter.getGameObject().getName()+" has fallen asleep.",
							sleepObject.getName()+" in clearing",JOptionPane.INFORMATION_MESSAGE,rc.getIcon());
				}
				RealmLogging.logMessage(
						testCharacter.getGameObject().getName(),
						"Has fallen asleep due to the presence of the "+sleepObject.getName()+".");
			}
		}
	}

	private static GameObject getSleepObject(CharacterWrapper testCharacter) {
		TileLocation current = testCharacter.getCurrentLocation();
		if (current.isInClearing()) {
			// First check to see if character has fatigued chits, and can rest
			if (testCharacter.getFatiguedChits().size()>0 && !testCharacter.hasCurse(Constants.WITHER)) {
				// Now see if there are any sleep treasures
				return TreasureUtility.getSleepObject(current);
			}
		}
		return null;
	}

	public DieRoller getRoller() {
		return roller;
	}

	public void setRoller(DieRoller roller) {
		this.roller = roller;
	}
	
	private void doHideAction() {
		if (!character.isHidden()) {
			TileLocation location = character.getCurrentLocation();
			GameObject noHideItem = ClearingUtility.getItemInClearingWithKey(location,Constants.NO_HIDE);
			if (character.hasCurse(Constants.SQUEAK)) {
				result = "Failed due to SQUEAK curse";
			}
			else if (noHideItem!=null) {
				result = "Failed due to the "+noHideItem.getName();
			}
			else {
				RealmCalendar cal = RealmCalendar.getCalendar(gameHandler.getClient().getGameData());
				HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(gameHandler.getClient().getGameData());
				boolean canHide = !cal.isHideDisabled(character.getCurrentMonth());
				if (!canHide && hostPrefs.hasPref(Constants.HOUSE3_SNOW_HIDE_EXCLUDE_CAVES) && location.isInClearing() && location.clearing.isCave()) {
					canHide = true;
				}
				
				if (canHide) {
					roller = DieRollBuilder.getDieRollBuilder(gameHandler.getMainFrame(),character).createHideRoller();
					if (roller.getHighDieResult() < 6) {
						result = "Succeeded";
						character.setHidden(true);
						for (CharacterWrapper follower : character.getActionFollowers()) {
							if (!follower.hasCurse(Constants.SQUEAK)) {
								follower.setHidden(true);
							}
						}
					}
					else {
						result = "Failed";
						if (character.hasLuck()) {
							int ret = JOptionPane.showConfirmDialog(
									gameHandler.getMainFrame(),
									"Do you want to re-roll this Hide roll?",
									"Luck",
									JOptionPane.YES_NO_OPTION,
									JOptionPane.INFORMATION_MESSAGE);
							if (ret==JOptionPane.YES_OPTION) {
								character.removeLuck(gameHandler.getMainFrame());
								doHideAction();
								return;
							}
						}
					}
					
					QuestRequirementParams params = new QuestRequirementParams();
					params.actionType = CharacterActionType.Hide;
					if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
						gameHandler.updateGlobalChat();
					}
				}
				else {
					result = "HIDE table is disabled, due to inclement weather.";
				}
			}
		}
		else {
			result = "N/A";
			QuestRequirementParams params = new QuestRequirementParams();
			params.actionType = CharacterActionType.Hide;
			if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
				gameHandler.updateGlobalChat();
			}
		}
	}

	private void doFortifyAction() {
		if (!character.isFortified()) {
			roller = DieRollBuilder.getDieRollBuilder(gameHandler.getMainFrame(),character).createFortifyRoller();
			if (roller.getHighDieResult() < 6) {
				result = "Succeeded";
				character.setFortified(true);
			}
			else {
				result = "Failed";
			}
		}
		else {
			result = "N/A";
		}
		
		QuestRequirementParams params = new QuestRequirementParams();
		params.actionType = CharacterActionType.Fortify;
		if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
			gameHandler.updateGlobalChat();
		}
	}

	private void doMoveAction() {
		doMoveAction(false);
	}
	private void doOffroadAction() {
		TileLocation current = character.getCurrentLocation();
		if (current.tile.getGameObject().hasThisAttribute(Constants.NO_OFFROAD_TRAVEL)) {
			result = "Cannot offroad travel in this tile.";
			completed = true;
			return;
		}

		character.checkForLostInTheMaze(current); // Lost in the Maze rule for Super Realm

		// Before starting, make sure that you aren't "lost in the maze" (expansion 1)
		if ((character.isCharacter() || character.isHiredLeader()) && !character.isMinion()) {
			RealmComponent discoverToLeave = ClearingUtility.findDiscoverToLeaveComponent(current,character);
			if (discoverToLeave!=null && CharacterWrapper.getIdForAction(character.getLastPerformedActionToday()) != ActionId.Move) {
				JOptionPane.showMessageDialog(gameHandler.getMainFrame(),"You are trapped in the "+discoverToLeave.getGameObject().getName()+"! MOVE is cancelled.",
						"Trapped!",JOptionPane.PLAIN_MESSAGE,discoverToLeave.getFaceUpIcon());
				cancelled = true;
				return;
			}
		}

		if (character.isTransmorphed()) {
			if (RealmComponent.getRealmComponent(character.getTransmorph()).getWeight().isMaximum()) {
				JOptionPane.showMessageDialog(gameHandler.getMainFrame(),"Your transmorphed form cannot move.");
				cancelled = true;
				return;
			}
		}
		
		result = "";
		character.removeOffroadTravelClearing();
		realmTable = new OffroadTravel(gameHandler.getMainFrame(),current);
		handleTable();
		if (character.getOffroadTravelClearing()!=0) {
			location = new TileLocation(current.tile.getClearing(character.getOffroadTravelClearing()));
		} else {
			completed = true;
			return;
		}
		character.removeOffroadTravelClearing();
		
		doMoveAction(true);
	}
	private void doMoveAction(boolean offroadTravel) {
		TileLocation current = character.getCurrentLocation();
		
		character.checkForLostInTheMaze(current); // Lost in the Maze rule for Super Realm
		
		// Before starting, make sure that you aren't "lost in the maze" (expansion 1)
		if ((character.isCharacter() || character.isHiredLeader()) && !character.isMinion()) {
			RealmComponent discoverToLeave = ClearingUtility.findDiscoverToLeaveComponent(current,character);
			if (discoverToLeave!=null && CharacterWrapper.getIdForAction(character.getLastPerformedActionToday()) != ActionId.Move) {
				JOptionPane.showMessageDialog(gameHandler.getMainFrame(),"You are trapped in the "+discoverToLeave.getGameObject().getName()+"! MOVE is cancelled.",
						"Trapped!",JOptionPane.PLAIN_MESSAGE,discoverToLeave.getFaceUpIcon());
				cancelled = true;
				return;
			}
		}
		
		if (character.isTransmorphed()) {
			if (RealmComponent.getRealmComponent(character.getTransmorph()).getWeight().isMaximum()) {
				JOptionPane.showMessageDialog(gameHandler.getMainFrame(),"Your transmorphed form cannot move.");
				cancelled = true;
				return;
			}
		}
		
		if (!offroadTravel) {
			result = "";
		}
		if (character.moveRandomly() && !current.isBetweenClearings()) {
			// Pick a random location
			DieRoller roller = new DieRoller();
			roller.adjustDieSize(25, 6);
			roller.addRedDie();
			roller.rollDice("Random Clearing");
			int c = roller.getTotal();
			
			// Find all clearings that match the number
			ArrayList<ClearingDetail> clearings = new ArrayList<>();
			for (PathDetail path : current.clearing.getConnectedPaths()) {
				ClearingDetail clearing = path.findConnection(current.clearing);
				if (clearing!=null) {
					if (clearing.getNum()==c) {
						if (!clearing.connectionHasThorns(current)) {
							clearings.add(clearing);
						}
					}
				}
			}
			
			// If none, cancel move action
			if (clearings.isEmpty()) {
				cancelled = false;
				completed = true;
				result = "Random move to clearing "+c+" is invalid!";
				return;
			}
			result = "Random move to clearing "+c+": ";
			
			if (clearings.size()==1) {
				// If one, do move action
				location = new TileLocation(clearings.get(0));
			}
			else {
				// If more than one, let player choose
				CenteredMapView.getSingleton().setMarkClearingAlertText("Random move to clearing "+c+": pick one!");
				CenteredMapView.getSingleton().markClearings(clearings,true);
				TileLocationChooser chooser = new TileLocationChooser(gameHandler.getMainFrame(),CenteredMapView.getSingleton(),current);
				chooser.setVisible(true);
				
				// Update the location
				CenteredMapView.getSingleton().markClearings(clearings,false);
				location = chooser.getSelectedLocation();
			}
		}
		
		// Player is moved to clearing
		if (location != null) {
			// clearing might NOT be on the same side, if a tile flipped somewhere, so update it here
			location.clearing = location.clearing.correctSide();
			
			// Validate that the player CAN move along the path (if discovery was needed)
			PathDetail path = current.hasClearing()
					? current.clearing.getConnectingPath(location.clearing)
					: null;
					
			boolean overridePath = false;
			boolean magicPath = false;
			boolean gates = false;
			boolean pathfinder = false;
			
			boolean validMove = true;
			
			if (!offroadTravel) {
				if (character.affectedByKey(Constants.MAGIC_PATH_EFFECT)) {
					magicPath = path == null && current.tile == location.tile?true:false;
					if (magicPath) {
						overridePath = true;
					}
				}
				
				if (character.canWalkWoods(current.tile,current.clearing,location.clearing) || (current.isTileOnly() && !current.isFlying())) {
					ArrayList<ClearingDetail> validClearings = new ArrayList<>();
					if (current.clearing!=null) {
						validClearings.addAll(current.clearing.getParent().getClearings());
					}
					else if (current.tile.equals(location.tile)) {
						validClearings.addAll(location.clearing.getParent().getClearings());
					}
					if (current.isBetweenClearings()) {
						validClearings.addAll(current.getOther().tile.getClearings());
					}
					if (validClearings.contains(location.clearing)) {
						overridePath = true;
					}
				}
				
				if (current.isBetweenClearings()) {
					validMove = current.clearing.equals(location.clearing) || current.getOther().clearing.equals(location.clearing);
					if(current.clearing.connectionHasThorns(current.getOther())) validMove = false;
				}
				
				if (!overridePath && path==null) {
					overridePath = ClearingUtility.canUseGates(character,location.clearing);
					gates = true;
				}
				
				if (path!=null && path.isHidden() && character.hasActiveInventoryThisKey(Constants.PATHFINDER)) {
					overridePath = true;
					pathfinder = true;
				}
			}
			
			if (validMove && (overridePath || magicPath || current.isBetweenClearings() || path!=null || offroadTravel)) {
				if (overridePath || offroadTravel || magicPath || current.isBetweenClearings() || character.validPath(path)) {					
					// Make sure that if the character is moving into a mountain clearing, check current clearing
					// to make sure monsters don't block the first half of that move
					if ((location.clearing.moveCost(character,current)>1 || offroadTravel) && RealmUtility.willBeBlocked(character,isFollowing,true)) {
						character.setBlocked(true);
						cancelled = true;
						result = "BLOCKED";
						return;
					}
					// Move followers - FIXME Not totally right... but close!
					ArrayList<CharacterWrapper> actionFollowers = character.getActionFollowers();
					
					if (actionFollowers.size()>0) {
						ArrayList<CharacterWrapper> canLeaveBehind = new ArrayList<>();
						ArrayList<CharacterWrapper> encumberedFollowers = new ArrayList<>();
						for (CharacterWrapper follower : actionFollowers) {
							if (!follower.foundHiddenEnemy(character.getGameObject())) {
								canLeaveBehind.add(follower);
							}
							if (!follower.canFollow()) {
								encumberedFollowers.add(follower);
							}
						}
						if (!encumberedFollowers.isEmpty()) {
							StringBuffer message = new StringBuffer();
							for (Iterator<CharacterWrapper> i=encumberedFollowers.iterator();i.hasNext();) {
								CharacterWrapper follower = i.next();
								if (message.length()>0) {
									if (i.hasNext()) {
										message.append(", ");
									}
									else {
										message.append(" and ");
									}
									message.append("the ");
								}
								else {
									message.append("The ");
								}
								message.append(follower.getGameObject().getName());
							}
							message.append(encumberedFollowers.size()==1?" is":" are");
							message.append(" encumbered\nand will be left behind.  Move anyway?");
							int ret = JOptionPane.showConfirmDialog(
									gameHandler.getMainFrame(),
									message.toString(),
									"Encumbered Followers",
									JOptionPane.YES_NO_OPTION,
									JOptionPane.INFORMATION_MESSAGE);
							if (ret==JOptionPane.NO_OPTION) {
								completed = false;
								return;
							}
						}
					}
					
					HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(gameHandler.getClient().getGameData());
					// First and foremost, make sure character can carry everything
					if (!character.canMove() && current.isInClearing()) {
						if (character.getWeight().isMaximum() || character.mustFly() || (hostPrefs.hasPref(Constants.SR_OPT_MOVEMENT_RESTRICTION) && !character.hasMoveChit(true,false))) {
							JOptionPane.showMessageDialog(gameHandler.getMainFrame(),"You cannot move.  Move action cancelled.");
							cancelled = true;
							return;
						}
						JOptionPane.showMessageDialog(gameHandler.getMainFrame(),"You cannot move with your current inventory.  Drop something first.");
						completed = false;
						return;
					}
					
					if (character.isMistLike()) {
						ArrayList<RealmComponent> followingHirelings = character.getFollowingHirelings();
						if (!followingHirelings.isEmpty()) {
							// Drop following hirelings in the clearing
							for (RealmComponent fh:followingHirelings) {
								if (!fh.getGameObject().hasThisAttribute(Constants.IGNORE_MIST_LIKE)) {
									ClearingUtility.moveToLocation(fh.getGameObject(),current);
								}
							}
						}
					}
					
					if (hostPrefs.hasPref(Constants.SR_NO_HORSES_IN_CAVES) && location.hasClearing() && location.clearing.isCave()) {
						for (GameObject item : character.getInventory()) {
							abandonHorse(item,character);
						}
						for (RealmComponent hireling : character.getFollowingHirelings()) {
							for (GameObject item : hireling.getHold()) {
								abandonHorse(item,hireling);
							}
						}
						for (CharacterWrapper follower : character.getActionFollowers()) {
							for (GameObject item : follower.getInventory()) {
								abandonHorse(item,follower);
							}
							for (RealmComponent hireling : follower.getFollowingHirelings()) {
								for (GameObject item : hireling.getHold()) {
									abandonHorse(item,hireling);
								}
							}
						}
					}
					
					boolean walkingTheWoods = (path==null || character.usesWalkingTheWoods(path)) && character.canWalkWoods(current.tile,current.clearing,location.clearing);
					if (hostPrefs.hasPref(Constants.SR_ADV_GROUNDED_MISSIONS_AND_TASKS)) {
						if (!character.moveRandomly() && !magicPath && !gates && !pathfinder && (!current.isTileOnly() || current.isFlying()) && walkingTheWoods) {
							for (GameObject item:character.getInventory()) {
								if (RealmComponent.getRealmComponent(item).isGoldSpecial()) {
									GoldSpecialChitComponent gs = (GoldSpecialChitComponent)RealmComponent.getRealmComponent(item);
									if (gs.isMission() || gs.isTask()) {
										gs.expireEffect(character);
										character.addFailedGoldSpecial(gs);
										TreasureUtility.doDrop(character,item,gameHandler.getUpdateFrameListener(),false);
										
										QuestRequirementParams qp = new QuestRequirementParams();
										qp.actionName = item.getName();
										qp.actionType = CharacterActionType.AbandonMissionCampaign;
										qp.targetOfSearch = gs.getGameObject();
										if (character.testQuestRequirements(gameHandler.getMainFrame(),qp)) {
											gameHandler.updateGlobalChat();
										}
									}
								}
							}
						}
					}
					
					// Here is the ACTUAL MOVE
					character.moveToLocation(gameHandler.getMainFrame(),location);
					if (location.hasClearing() && location.clearing.isEdge()) {
						// Character has left the map
						character.makeGone();
					}
					PathDetail reverse = null;
					if (path!=null) {
						reverse = path.getEdgePathFromOtherTile();
						if (!overridePath && !offroadTravel) {
							character.updatePathKnowledge(path);
						}
					}
					if (reverse!=null && !overridePath && !offroadTravel) {
						character.updatePathKnowledge(reverse);
					}
					
					if (magicPath) {
						character.getGameObject().removeThisAttribute(Constants.MAGIC_PATH_EFFECT);
					}
					
					if ((hostPrefs.hasPref(Constants.FE_KILLER_CAVES)) && location.hasClearing() && location.clearing.isCave()) {
						for (GameObject item : character.getInventory()) {
							if (RealmComponent.getRealmComponent(item).isHorse() && !item.hasThisAttribute(Constants.STEED_IN_CAVES_AND_WATER)) {
								TreasureUtility.doDeactivate(gameHandler.getMainFrame(), character, item);
								if (!item.hasThisAttribute(Constants.STEED_SURVIVES_CAVES)) {
									if (hostPrefs.hasPref(Constants.FE_KILLER_CAVES)) {
										RealmUtility.makeDead(RealmComponent.getRealmComponent(item));
									}
								}
								if (item.hasThisAttribute(Constants.BREAK_CONTROL_WHEN_INACTIVE)) {
									SpellMasterWrapper spellmaster = SpellMasterWrapper.getSpellMaster(gameHandler.getClient().getGameData());
									for (SpellWrapper spell : spellmaster.getAffectingSpells(item)) {
										if (spell.isControlHorseSpell()) spell.expireSpell();
									}
								}
							}
						}
					}
					
					if (location.hasClearing() && location.clearing.isWater()) {
						RealmCalendar cal = RealmCalendar.getCalendar(gameHandler.getClient().getGameData());
						if (cal.isFlood(gameHandler.getGame().getMonth())) {
							character.setWeatherFatigue(character.getWeatherFatigue()+1);
						}
					}
					
					for (CharacterWrapper follower :  actionFollowers) {
						if (((!overridePath||walkingTheWoods) && !offroadTravel) || path!=null || gates) {
							if (follower.canFollow()) {
								boolean followerMovesWithGuide = true;
								if (walkingTheWoods && path == null) {
									if (!follower.canWalkWoods(current.tile,current.clearing,location.clearing)) {
										followerMovesWithGuide = false;
									}
								}
								if (followerMovesWithGuide) {
									follower.moveToLocation(gameHandler.getMainFrame(),location);
									// Followers ALWAYS learn secrets
									if ((!overridePath||walkingTheWoods) && !offroadTravel) {
										follower.updatePathKnowledge(path);
										if (reverse!=null) {
											follower.updatePathKnowledge(reverse);
										}
									}
								}
								if (gates) {
									for (RealmComponent gateRc : current.clearing.getClearingComponents(false)) {
										if (gateRc.isGate() && character.hasOtherChitDiscovery(gateRc.getGameObject().getName())) {
											follower.addOtherChitDiscovery(gateRc.getGameObject().getName());
										}
									}
									for (RealmComponent gateRc : location.clearing.getClearingComponents(false)) {
										if (gateRc.isGate() && character.hasOtherChitDiscovery(gateRc.getGameObject().getName())) {
											follower.addOtherChitDiscovery(gateRc.getGameObject().getName());
										}
									}
								}
								if (location.hasClearing() && location.clearing.isEdge()) {
									follower.makeGone();
								}
							}
							else {
								// PCT-Flow: step 6.iv-vi (Batch-NLF-In) — encumbered follower left behind
								// mid-move. See Phasing_Character_Turn_Flow.txt.
								// Oops, follower was likely encumbered!  Take 'em off the list!
								// Runs during dispatch, before this phase's addActionPhasePerformedToday()
								// increment, so stamp with +1 (same reasoning as the ditch/voluntary-stop sites).
								follower.markReleasedFromGuide(character, character.getNumberOfPerformedActionPhasesToday()+1);
								character.removeActionFollower(follower,null,null);
							}
						}
						else {
							// PCT-Flow: step 6.iv-vi (Batch-NLF-In) — follower can't walk the woods with the
							// guide. See Phasing_Character_Turn_Flow.txt.
							// Oops, follower can't follow character because he is walking woods
							follower.markReleasedFromGuide(character, character.getNumberOfPerformedActionPhasesToday()+1);
							character.removeActionFollower(follower,null,null);
						}
					}
					
					QuestRequirementParams params = new QuestRequirementParams();
					params.actionType = CharacterActionType.Move;
					if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
						gameHandler.updateGlobalChat();
					}
					
					if (gameHandler.isOption(RealmSpeakOptions.MAP_FOLLOW_CHARACTER)) {
						gameHandler.getInspector().getMap().centerOn(character.getCurrentLocation());
					}
					gameHandler.updateCharacterFrames();
					if (!offroadTravel) {
						result = result+"moved";
					}
					
					if (magicPath) {
						result = result+" (using Magic Path)";
					}
					if ((!overridePath||walkingTheWoods) && !offroadTravel && !current.isBetweenClearings() && (path.isNarrow() || (reverse!=null && reverse.isNarrow()))) {
						// Other characters in the same clearing who have found hidden enemies
						// for the day should gain a discovery when this move occurs (on either end of the path!)
						// Exception: minions (Familiar, Phantasm) cannot be spied on per MR rules.
						if (!character.isMinion() && current.hasClearing() && !hostPrefs.hasPref(Constants.SR_NO_SPYING)) {
							for (RealmComponent rc:current.clearing.getClearingComponents()) {
								if (rc.canSpy() && !rc.getGameObject().equals(character.getGameObject())) {
									CharacterWrapper spy = new CharacterWrapper(rc.getGameObject());
									if (!character.isHidden() || spy.foundHiddenEnemy(character.getGameObject())) {
										spy.updatePathKnowledge(path); // spy's that see character leave only get the path they are leaving on!
									}
								}
							}
							for (RealmComponent rc:location.clearing.getClearingComponents()) {
								if (rc.canSpy() && !rc.getGameObject().equals(character.getGameObject())) {
									CharacterWrapper spy = new CharacterWrapper(rc.getGameObject());
									if (!character.isHidden() || spy.foundHiddenEnemy(character.getGameObject())) {
										// spy's that see a character enter only get the reverse, unless there isn't one.
										if (reverse==null) {
											spy.updatePathKnowledge(path);
										}
										else {
											spy.updatePathKnowledge(reverse);
										}
									}
								}
							}
						}
						if (!character.isMinion()) {
							for (CharacterWrapper follower : character.getActionFollowers()) {
								follower.updatePathKnowledge(path);
								if (reverse!=null) {
									follower.updatePathKnowledge(reverse);
								}
							}
						}
					}
				}
				else {
					cancelled = true;
					result = "Cannot Move: undiscovered or thorned path";
				}
			}
			else {
				cancelled = true;
				result = "Cannot Move: no path";
			}
		}
		else {
			// this should never happen
			throw new IllegalStateException("null clearing during ActionRow.process!");
		}
		if (cancelled && turnPanel.getActionControlManager()!=null) {
			JOptionPane.showMessageDialog(gameHandler.getMainFrame(),result,"Move Cancelled",JOptionPane.WARNING_MESSAGE);
		}
	}

	private void abandonHorse(GameObject item, CharacterWrapper character) {
		if (RealmComponent.getRealmComponent(item).isHorse() && !item.hasThisAttribute(Constants.STEED_IN_CAVES_AND_WATER)) {
			TreasureUtility.doDeactivate(gameHandler.getMainFrame(), character, item);
			if (!item.hasThisAttribute(Constants.STEED_SURVIVES_CAVES)) {
				TreasureUtility.doDrop(character,item,gameHandler.getUpdateFrameListener(),false);
			}
			if (item.hasThisAttribute(Constants.BREAK_CONTROL_WHEN_INACTIVE)) {
				SpellMasterWrapper spellmaster = SpellMasterWrapper.getSpellMaster(gameHandler.getClient().getGameData());
				for (SpellWrapper spell : spellmaster.getAffectingSpells(item)) {
					if (spell.isControlHorseSpell()) {
						spell.expireSpell();
					}
				}
			}
		}
	}

	private void abandonHorse(GameObject item, RealmComponent hireling) {
		if (RealmComponent.getRealmComponent(item).isHorse() && !item.hasThisAttribute(Constants.STEED_IN_CAVES_AND_WATER)) {
			item.removeThisAttribute(Constants.ACTIVATED);
			if (!item.hasThisAttribute(Constants.STEED_SURVIVES_CAVES)) {
				TreasureUtility.doDrop(new CharacterWrapper(hireling.getGameObject()),item,null,false);
			}
			if (item.hasThisAttribute(Constants.BREAK_CONTROL_WHEN_INACTIVE)) {
				SpellMasterWrapper spellmaster = SpellMasterWrapper.getSpellMaster(gameHandler.getClient().getGameData());
				for (SpellWrapper spell : spellmaster.getAffectingSpells(item)) {
					if (spell.isControlHorseSpell()) {
						spell.expireSpell();
					}
				}
			}
		}
	}

	private void doSearchAction() {
		if (character.hasCurse(Constants.EYEMIST)) {
			result = "Cannot SEARCH with EYEMIST curse.";
			return;
		}
		// Player chooses from one type of search table
		RealmTable searchTable = null;
		TileLocation current = character.getCurrentLocation(); // shouldn't be able to do a search if not in a clearing!
		
		HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(gameHandler.getClient().getGameData());
		boolean canUseMagicSight = false;
		boolean mustUseMagicSight = false;
		boolean optionalRule = hostPrefs.hasPref(Constants.SR_MAGIC_SIGHT_OPTIONAL);
		if (optionalRule) {
			canUseMagicSight = character.canUseMagicSight();
		}
		mustUseMagicSight = character.mustUseMagicSight(optionalRule); // magic sight limits what character can do
		
		// choose from Peer, Locate, Loot, ReadingRunes
		// Should be able to cancel to stop a playAll
		ButtonOptionDialog chooseSearch = new ButtonOptionDialog(gameHandler.getMainFrame(), null, "Search:", "", true);
		if (mustUseMagicSight && !canUseMagicSight) {
			addTableToChooser(chooseSearch,RealmTable.magicSight(gameHandler.getMainFrame()));
		}
		else {
			if (canUseMagicSight) {
				addTableToChooser(chooseSearch,RealmTable.magicSight(gameHandler.getMainFrame()));
			}
			if (hostPrefs.hasPref(Constants.FE_SEARCH_TABLES)) {
				addTableToChooser(chooseSearch,RealmTable.search1ed(gameHandler.getMainFrame(),null));
			}
			
			if (character.getPeerAny()) {
				if (!hostPrefs.hasPref(Constants.FE_SEARCH_TABLES)) {
					addTableToChooser(chooseSearch,RealmTable.peerAny(gameHandler.getMainFrame()));
				}
				else {
					addTableToChooser(chooseSearch,RealmTable.peerAny1ed(gameHandler.getMainFrame()));
				}
			}
			else {
				RealmCalendar cal = RealmCalendar.getCalendar(gameHandler.getClient().getGameData());
				boolean canPeer = character.canPeer() && !cal.isPeerDisabled(character.getCurrentMonth());
				
				if (!hostPrefs.hasPref(Constants.FE_SEARCH_TABLES)) {
					addTableToChooser(chooseSearch,RealmTable.peer(gameHandler.getMainFrame(),null),canPeer);
					if (current.clearing.isMountain()) {
						// If in a mountain clearing, allow peer into mountain/woods clearing in same or adjacent tiles
						addTableToChooser(chooseSearch,RealmTable.mountainPeer(gameHandler.getMainFrame()),canPeer);
					}
				}
				else {
					addTableToChooser(chooseSearch,RealmTable.peer1ed(gameHandler.getMainFrame(),null),canPeer);
					if (current.clearing.isMountain()) {
						// If in a mountain clearing, allow peer into mountain/woods clearing in same or adjacent tiles
						addTableToChooser(chooseSearch,RealmTable.mountainPeer1ed(gameHandler.getMainFrame()),canPeer);
					}
				}
			}
			
			if (!hostPrefs.hasPref(Constants.FE_SEARCH_TABLES)) {
				addTableToChooser(chooseSearch,RealmTable.locate(gameHandler.getMainFrame(),null));
			}
			else {
				addTableToChooser(chooseSearch,RealmTable.locate1ed(gameHandler.getMainFrame(),null));
			}
		}
		
		for (RealmComponent rc:current.clearing.getClearingComponents()) {
			// Loot is a special case, as it requires a TL
			if (rc.getGameObject().hasThisAttribute(RealmComponent.TREASURE_LOCATION)) {
				if (/*!rc.getGameObject().hasThisAttribute("discovery") ||*/ // Why did I have this?
						character.hasTreasureLocationDiscovery(rc.getGameObject().getName())) {
					
					// no point in looting if nothing is left! (exception: Sites with TableLoot)
					if (TreasureUtility.getTreasureCount(rc.getGameObject(),character)>0 || rc.getGameObject().hasAttributeBlock("table")) {
						// can't loot sites that still need to be opened (crypt, vault)
						if (!rc.getGameObject().hasThisAttribute(Constants.NEEDS_OPEN)) {
							Loot loot = (Loot)RealmTable.loot(gameHandler.getMainFrame(),character,rc.getGameObject(),gameHandler.getUpdateFrameListener());
							if (((!mustUseMagicSight || canUseMagicSight) || (loot instanceof TableLoot)) && character.canLoot(rc)) {
								addTableToChooser(chooseSearch,loot);
							}
						}
					}
										
					// any spells for Read Runes?
					if ((!mustUseMagicSight || canUseMagicSight) && !rc.getGameObject().hasThisAttribute(RealmComponent.TREASURE_WITHIN_TREASURE) && character.isCharacter() && SpellUtility.getSpellCount(rc.getGameObject(),null,true)>0) {
						addTableToChooser(chooseSearch,RealmTable.readRunes(gameHandler.getMainFrame(),rc.getGameObject()));
					}
				}
			}
			else if (rc.isTraveler() && rc.getOwnerId()==null && rc.getGameObject().hasThisAttribute(Constants.CAPTURE)) {
				addTableToChooser(chooseSearch,RealmTable.capture(gameHandler.getMainFrame(),(TravelerChitComponent)rc));
			}
		}
		
		ArrayList<GameObject> openableSites = character.getAllOpenableSites();
		if (!openableSites.isEmpty()) {
			String message = "Open";
			chooseSearch.addSelectionObject(message);
			IconGroup group = new IconGroup(IconGroup.HORIZONTAL,2);
			for (GameObject go:openableSites) {
				group.addIcon(RealmComponent.getRealmComponent(go).getIcon());
			}
			chooseSearch.setSelectionObjectIcon(message,group);
		}
		
		if ((!mustUseMagicSight || canUseMagicSight) && ClearingUtility.getAbandonedItemCount(current)>0) {
			// don't need hint icons for clearing loots...
			chooseSearch.addSelectionObject(RealmTable.loot(gameHandler.getMainFrame(),character,current,gameHandler.getUpdateFrameListener()));
		}
		
		// check player inventory
		if ((!mustUseMagicSight || canUseMagicSight)) {
			for (GameObject item:character.getEnhancingItems()) {
				if (!item.hasThisAttribute(RealmComponent.TREASURE_WITHIN_TREASURE) && SpellUtility.getSpellCount(item,null,true)>0) {
					addTableToChooser(chooseSearch,RealmTable.readRunes(gameHandler.getMainFrame(),item));
				}
			}
		}
		
		chooseSearch.setLocationRelativeTo(gameHandler.getMainFrame());
		chooseSearch.pack();
		chooseSearch.setVisible(true);
		
		Object selected = chooseSearch.getSelectedObject();
		if (selected instanceof String) {
			// Currently, the only String possibility, is the option to open the VAULT
			// This is a bit hacky, but will work for now.
			character.markAllInventoryNotNew();
			TreasureUtility.openOneObject(turnPanel.getGameHandler().getMainFrame(),character,openableSites,turnPanel.getGameHandler().getUpdateFrameListener(),false);
			doSearchAction(); // recurses because we don't want to use up a search
			return;
		}
		searchTable = (RealmTable)selected;

		if (searchTable==null) {
			// player cancelled the dialog, so get out of here
			completed = false;
			return;
		}

		if (searchTable.fulfilledPrerequisite(gameHandler.getMainFrame(),character)) {
			character.markAllInventoryNotNew();
			realmTable = searchTable;
			handleTable();
		}
		else {
			// Didn't fulfill prerequisite (ie., fatigue a chit), so cancel the action.
			completed = false;
		}
	}

	private void addTableToChooser(ButtonOptionDialog chooser,RealmTable table) {
		addTableToChooser(chooser,table,true);
	}

	private void addTableToChooser(ButtonOptionDialog chooser,RealmTable table,boolean enabled) {
		chooser.addSelectionObject(table,enabled);
		chooser.setSelectionObjectIcon(table,table.getHintIcon(character));
	}

	private static final String TRADE_BUY = "BUY";
	private static final String TRADE_SELL = "SELL";
	private static final String TRADE_REPAIR = "Repair Armor";
	private static final String TRADE_REPAIR_BLACKSMITH = "Repair Armor (Blacksmith)";
	private static final String TRADE_CLERIC = "Cleric Services";
	private static final String TRADE_JOIN = "Join Guild";
	private static final String TRADE_LEAVE = "Leave Guild";
	private static final String TRADE_SERVICES = "Guild Services";
	private void doTradeAction() {
		HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(gameHandler.getClient().getGameData());
		// Player chooses from all native leaders in the clearing
		// Player then chooses from items for sale
		TileLocation tl = character.getCurrentLocation();
		ArrayList<RealmComponent> traders = ClearingUtility.getAllTraders(character,tl.clearing);
		if (!traders.isEmpty()) { // need traders to trade!
			// Select a trader
			RealmComponentOptionChooser chooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Select trade action:",true);
			int keyN = 0;
			for (RealmComponent rc:traders) {
				if (rc.isTraveler()) {
					chooser.addRealmComponent(rc,rc.getGameObject().getName());
				}
				else if (rc.isGuild()) {
					if (character.hasOtherChitDiscovery(rc.getGameObject().getName())) {
						String key = null;
						if (character.isGuildMember(rc)) {
							key = chooser.generateOption(TRADE_SERVICES);
						}
						else if ((character.getCurrentGuild()==null && !character.hasGuildJoinRequirement()) || hostPrefs.hasPref(Constants.GUILDS_LEAVING)) {
							key = chooser.generateOption(TRADE_JOIN);
						}
						else if (hostPrefs.hasPref(Constants.GUILDS_LEAVING) && (character.getCurrentGuild()!=null || character.hasGuildJoinRequirement())) {
							if (character.getCurrentGuild(false).matches(rc.getGameObject().getThisAttribute(RealmComponent.GUILD))) {
								key = chooser.generateOption(TRADE_LEAVE);
							}
						}
						if (key!=null) {
							chooser.addRealmComponentToOption(key,rc,RealmComponentOptionChooser.DisplayOption.Darkside);
						}
						for (int n=0;n<2;n++) {
							int relationship = RealmUtility.getRelationshipBetween(character,rc);
							String relName = RealmUtility.getRelationshipNameFor(relationship);
							key = "N"+(keyN++);
							String text = (n==0?TRADE_BUY:TRADE_SELL)+" ("+relName+")";
							chooser.addOption(key,text);
							chooser.addRealmComponentToOption(key,rc,RealmComponentOptionChooser.DisplayOption.Darkside);
						}
					}
				}
				else {
					if (!rc.getGameObject().hasThisAttribute(Constants.NO_BUYING)) {
						String key = "N"+(keyN++);
						chooser.addOption(key,TRADE_BUY);
						chooser.addRealmComponentToOption(key,rc);
					}
					if (!rc.getGameObject().hasThisAttribute(Constants.NO_SELLING)) {
						String key = "N"+(keyN++);
						chooser.addOption(key,TRADE_SELL);
						chooser.addRealmComponentToOption(key,rc);
					}
					if (hostPrefs.hasPref(Constants.HOUSE3_DWELLING_ARMOR_REPAIR)) {
						if (TreasureUtility.getDamagedArmor(character.getSellableInventory()).size()>0) {
							String key = chooser.generateOption(TRADE_REPAIR);
							chooser.addRealmComponentToOption(key,rc);
						}
					}
				}
				if (rc.getGameObject().hasThisAttribute(Constants.BLACKSMITH)) {
					if (TreasureUtility.getDamagedArmor(character.getSellableInventory()).size()>0) {
						String key = chooser.generateOption(TRADE_REPAIR_BLACKSMITH);
						chooser.addRealmComponentToOption(key,rc);
					}
				}
				if (rc.getGameObject().hasThisAttribute(Constants.CLERIC)) {
					String key = chooser.generateOption(TRADE_CLERIC);
					chooser.addRealmComponentToOption(key,rc);
				}
			}
			chooser.addOption("none","No Trade");
			chooser.setVisible(true);
			String selText = chooser.getSelectedText();
			if (selText!=null) {
				character.markAllInventoryNotNew();
				if ("No Trade".equals(selText)) {
					result = "Cancelled Trade";
					return;
				}
				RealmComponent trader = chooser.getFirstSelectedComponent();
				if (trader.isTraveler()) {
					Store store = Store.getStore((TravelerChitComponent)trader,character);
					if (store!=null && store.canUseStore()) {
						result = store.doService(gameHandler.getMainFrame());
						if (result==null) completed = false;
					}
					else {
						JOptionPane.showMessageDialog(gameHandler.getMainFrame(),store.getReasonStoreNotAvailable(),"Store Not Available!",JOptionPane.PLAIN_MESSAGE,trader.getIcon());
						completed = false;
					}
				}
				else if (trader.isGuild() && selText.equals(TRADE_JOIN)) {
					character.setCurrentGuild(trader.getGameObject().getThisAttribute(RealmComponent.GUILD));
					if (hostPrefs.hasPref(Constants.GUILDS_JOIN_REQUIREMENT)) {
						character.setGuildJoinRequirement(true);
						result = "Accepted the guild join requirement of "+trader.getGameObject().getName();
					} else {
						if (hostPrefs.hasPref(Constants.GUILDS_START_LEVEL)) {
							character.setCurrentGuildLevel(0);
						}
						else {
							character.setCurrentGuildLevel(1);
							if (hostPrefs.hasPref(Constants.GUILDS_BENEFITS)) {
								GuildStore store = Store.getGuildStore((GuildChitComponent)trader,character);
								store.applyGuildBenefit1(gameHandler.getMainFrame(), character);
							}
						}
						result = "Joined the "+trader.getGameObject().getName();
					}
					if (hostPrefs.hasPref(Constants.GUILDS_QUESTS_FOR_MEMBERS_ONLY)) {
						character.discardNonEligibleGuildQuests();
					}
				}
				else if (trader.isGuild() && selText.equals(TRADE_LEAVE)) {
					character.clearGuild();
					result = "Left the "+trader.getGameObject().getName();
					if (hostPrefs.hasPref(Constants.GUILDS_QUESTS_FOR_MEMBERS_ONLY)) {
						character.discardNonEligibleGuildQuests();
					}
				}
				else if (trader.isGuild() && selText.equals(TRADE_SERVICES)) {
					GuildStore store = Store.getGuildStore((GuildChitComponent)trader,character);
					if (hostPrefs.hasPref(Constants.GUILDS_NO_SERVICES)) {
						JOptionPane.showMessageDialog(gameHandler.getMainFrame(),"No Guild Services","Store Not Available!",JOptionPane.PLAIN_MESSAGE,trader.getIcon());
						completed = false;
					}
					else if (store!=null && store.canUseStore()) {
						result = store.doService(gameHandler.getMainFrame());
						if (result==null) completed = false;
					}
					else {
						String reason = store==null?"No Store Found?!?":store.getReasonStoreNotAvailable();
						JOptionPane.showMessageDialog(gameHandler.getMainFrame(),reason,"Store Not Available!",JOptionPane.PLAIN_MESSAGE,trader.getIcon());
						completed = false;
					}
				}
				else {
					if (selText.startsWith(TRADE_BUY)) selText = TRADE_BUY;
					if (selText.startsWith(TRADE_SELL)) selText = TRADE_SELL;
					processTrade(trader,selText,hostPrefs);
				}
				
				if (!negate && completed && trader.isNative()) {
					String nativeName = trader.getGameObject().getThisAttribute(RealmComponent.NATIVE);
					GamePool pool = new GamePool(character.getGameData().getGameObjects());
					ArrayList<GameObject> boxes = pool.find("summon_n="+nativeName.toLowerCase());
					for (GameObject box : boxes) {
						ClearingUtility.dumpTravelersToTile(tl.tile.getGameObject(),box,tl.clearing.getNum());
					}
				}
				
				if (!negate && completed && hostPrefs.hasPref(Constants.QST_SR_QUESTS) && !character.isBlocked() && (trader.isNative() || trader.isVisitor() || trader.isTraveler())) {
					boolean tradedQuests = false;
					ArrayList<QuestCardComponent> unfinishedQuests = character.getUnfinishedNotAllPlayQuests();
					ArrayList<QuestCardComponent> characterQuests = new ArrayList<>();
					for (QuestCardComponent quest : unfinishedQuests) {
						if (!(new Quest(quest.getGameObject()).isSticky())) {
							characterQuests.add(quest);
						}
					}
					ArrayList<QuestCardComponent> traderQuests = new ArrayList<>();
					ArrayList<GameObject> questsToNote = new ArrayList<>();
					GameObject holder = null;
					if (trader.isNative()) {
						holder = SetupCardUtility.getDenizenHolder(trader.getGameObject());
						for(GameObject item:holder.getHold()) {
							if ((RealmComponent.getRealmComponent(item)).isQuest()) {
								traderQuests.add((QuestCardComponent) RealmComponent.getRealmComponent(item));
								questsToNote.add(item);
							}
						}
					}
					else {
						for (GameObject item : trader.getHold()) {
							if ((RealmComponent.getRealmComponent(item)).isQuest()) {
								traderQuests.add((QuestCardComponent) RealmComponent.getRealmComponent(item));
								questsToNote.add(item);	
							}
						}
					}
					
					if (!characterQuests.isEmpty() && traderQuests!=null && !traderQuests.isEmpty()) {
						RealmComponentOptionChooser traderQuestChooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Select quest to trade:",true);
						for (RealmComponent quest:traderQuests) {
							traderQuestChooser.addRealmComponent(quest,quest.getGameObject().getName());
						}
						traderQuestChooser.addOption("none","No Trade");
						traderQuestChooser.setVisible(true);
						String selectedTraderQuest = traderQuestChooser.getSelectedText();
						if (selectedTraderQuest!=null && selectedTraderQuest!="No Trade") {
							RealmComponentOptionChooser characterQuestChooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Select quest to trade:",true);
							for (RealmComponent quest:characterQuests) {
								characterQuestChooser.addRealmComponent(quest,quest.getGameObject().getName());
							}
							characterQuestChooser.addOption("none","No Trade");
							characterQuestChooser.setVisible(true);
							String selectedCharacterQuest = characterQuestChooser.getSelectedText();
							if (selectedCharacterQuest!=null && selectedTraderQuest!="No Trade") {
								RealmComponent quest1 = traderQuestChooser.getFirstSelectedComponent();
								RealmComponent quest2 = characterQuestChooser.getFirstSelectedComponent();
								
								character.removeQuest(new Quest(quest2.getGameObject()));
								if (trader.isNative()) {
									holder.remove(quest1.getGameObject());
									holder.add(quest2.getGameObject());
								} else {
									trader.getGameObject().remove(quest1.getGameObject());
									trader.getGameObject().add(quest2.getGameObject());
								}
								character.addQuest(gameHandler.getMainFrame(), new Quest(quest1.getGameObject()));
								tradedQuests = true;
								questsToNote.remove(quest1.getGameObject());
								questsToNote.add(quest2.getGameObject());
								character.addNoteTrade(trader.getGameObject(),questsToNote);
								gameHandler.updateGlobalChat();
							}
						}
					}
					if (!tradedQuests) {
						character.addNoteTrade(trader.getGameObject(),questsToNote);
					}
				}
			}
			else {
				completed = false;
			}
		}
		
		if (!negate) {
			QuestRequirementParams params = new QuestRequirementParams();
			params.actionType = CharacterActionType.Trading;
			if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
				gameHandler.updateGlobalChat();
			}
		}
	}

	private void processTrade(RealmComponent trader,String tradeAction,HostPrefWrapper hostPrefs) {
		ArrayList<GameObject> hold = null;
		ArrayList<GameObject> holdToNote = null;
		String traderName = trader.isNative()?trader.getGameObject().getThisAttribute("native"):trader.getGameObject().getName();
		String relName = RealmUtility.getRelationshipNameFor(character,trader);
		String traderRel = traderName+" ("+relName+")";
		if (TRADE_BUY.equals(tradeAction)) {
			hold = new ArrayList<>();
			holdToNote = new ArrayList<>();
			if (trader.isNative()) {
				// Native Leader - trade with their dwelling's hold
				GameObject holder = SetupCardUtility.getDenizenHolder(trader.getGameObject());
				for(GameObject go:holder.getHold()) {
					holdToNote.add(go);
					if (!go.hasThisAttribute(Constants.VALUABLE) && !(RealmComponent.getRealmComponent(go)).isQuest()) {
						hold.add(go);
					}
				}
			}
			else {
				// Visitor or Guild - trade directly with their hold
				for(GameObject go:trader.getGameObject().getHold()) {
					holdToNote.add(go);
					RealmComponent rc = RealmComponent.getRealmComponent(go);
					if (!go.hasThisAttribute(Constants.VALUABLE) && !rc.isQuest() &&(!rc.isSpell() || character.canLearn(go))) {
						hold.add(go);
					}
				}
			}
			
			// Find and add any boons for this trader
			hold.addAll(character.getBoons(trader.getGameObject()));
			
			// Update the character notebook accordingly
			character.addNoteTrade(trader.getGameObject(),holdToNote);
		}
		else if (TRADE_REPAIR.equals(tradeAction) || TRADE_REPAIR_BLACKSMITH.equals(tradeAction)) {
			hold = TreasureUtility.getDamagedArmor(character.getSellableInventory());
		}
		else if (TRADE_CLERIC.equals(tradeAction)) {
			completed = handleClericService();
			return;
		}
		else { // TRADE_SELL
			hold = character.getSellableInventory();
		}
		
		if (!hold.isEmpty()) {
			// Cool - now do trading
			
			boolean unhide = false;
			// First, make sure all treasures are marked as "seen"
			for (GameObject item : hold) {
				if (!item.hasThisAttribute(Constants.TREASURE_SEEN)) {
					item.setThisAttribute(Constants.TREASURE_SEEN);
					if (item.hasThisAttribute(Constants.NO_HIDE)) {
						unhide = true;
					}
				}
			}
			if (unhide) {
				TileLocation current = character.getCurrentLocation();
				character.setHidden(false);
				if (current!=null && current.hasClearing()) {
					for (RealmComponent rc:current.clearing.getClearingComponents()) {
						if (rc.isCharacter()) {
							(new CharacterWrapper(rc.getGameObject())).setHidden(false);
						}
					}
				}
			}
			
			// Just in case the Flowers of Rest are here, we'd better check for sleep...
			checkSleep();
			if (character.isSleep()) {
				// oops!
				return;
			}
			
			RealmTradeDialog tradeDialog;
			if (TRADE_BUY.equals(tradeAction)) {
				// Buying
				tradeDialog = new RealmTradeDialog(gameHandler.getMainFrame(),"Select an item or spell to BUY from "+traderRel+":",false,false,true);
				
				// Log what is being offered up
				StringBufferedList sb = new StringBufferedList();
				for(GameObject go:hold) {
					RealmComponent rc = RealmComponent.getRealmComponent(go);
					if (go.hasThisAttribute(RealmComponent.TREASURE) && !hostPrefs.hasPref(Constants.HOUSE1_NO_SECRETS)) {
						sb.append("Treasure");
					}
					else if (rc.isSpell() && !hostPrefs.hasPref(Constants.HOUSE1_NO_SECRETS)) {
						sb.append("Spell");
					}
					else {
						sb.append(go.getName());
					}
				}
				sb.countIdenticalItems();
				gameHandler.broadcast(character.getGameObject().getName(),"Buying from "+trader.getGameObject().getName()+".");
				gameHandler.broadcast(character.getGameObject().getName(),"Available for sale: "+sb.toString());
			}
			else if (TRADE_REPAIR.equals(tradeAction)) {
				// Repair
				tradeDialog = new RealmTradeDialog(gameHandler.getMainFrame(),"Select armor to have "+traderRel+" REPAIR:",false,true,false);
				tradeDialog.setRepairMode(true);
			}
			else if (TRADE_REPAIR_BLACKSMITH.equals(tradeAction)) {
				// Repair
				tradeDialog = new RealmTradeDialog(gameHandler.getMainFrame(),"Select armor to have "+traderRel+" REPAIR:",false,true,false);
				tradeDialog.setRepairMode(true);
			}
			else {
				// Selling
				boolean allowMultiple = true;
				if (hostPrefs.hasPref(Constants.SR_ADV_SELLING)) {
					allowMultiple = false;
				}
				tradeDialog = new RealmTradeDialog(gameHandler.getMainFrame(),"Select item(s) to SELL to "+traderRel+":",allowMultiple,true,false);
			}
			tradeDialog.setDealingCharacter(character);
			tradeDialog.setTrader(trader);
			tradeDialog.setTradeObjects(hold);
			tradeDialog.setVisible(true);
			
			Collection<RealmComponent> selComponents = tradeDialog.getSelectedRealmComponents();
			// Cancel when buying ends action
			if (selComponents == null && TRADE_BUY.equals(tradeAction)) {
				completed = false;
				return;
			}
			if (selComponents == null && TRADE_SELL.equals(tradeAction)) {
				completed = false;
				return;
			}
			
			if (selComponents!=null && selComponents.size()>0) {
				boolean repair = TRADE_REPAIR.equals(tradeAction) || TRADE_REPAIR_BLACKSMITH.equals(tradeAction);
				if (TRADE_BUY.equals(tradeAction) || repair) { // TRADE_BUY or TRADE_REPAIR
					
					// Can only be one item purchased
					RealmComponent merchandise = selComponents.iterator().next();
					
					// Let's make sure this item CAN be bought
					if (!repair) {
						int famePrice = TreasureUtility.getFamePrice(merchandise.getGameObject(),trader.getGameObject());
						if (famePrice>0 && character.hasCurse(Constants.DISGUST)) {
							JOptionPane.showMessageDialog(
									gameHandler.getMainFrame(),
									"That item would cost fame, but you are affected by the curse DISGUST.",
									"Invalid Purchase",
									JOptionPane.INFORMATION_MESSAGE,
									merchandise.getFaceUpIcon());
							completed = false;
							return;
						}
						if (famePrice>character.getFame() && hostPrefs.hasPref(Constants.HOUSE1_NO_NEGATIVE_POINTS)) {
							if (famePrice>character.getFame()) {
								JOptionPane.showMessageDialog(
										gameHandler.getMainFrame(),
										"That item would cause your fame to be negative, which violates the host's rules.",
										"Invalid Purchase",
										JOptionPane.INFORMATION_MESSAGE,
										merchandise.getFaceUpIcon());
								completed = false;
								return;
							}
						}
					}
					
					GameObject go = merchandise.getGameObject();
					String merchandiseName = "the "+go.getName();
					if (go.hasThisAttribute(RealmComponent.TREASURE) && !hostPrefs.hasPref(Constants.HOUSE1_NO_SECRETS)) {
						merchandiseName = "a treasure";
					}
					
					if (repair) {
						gameHandler.broadcast(character.getGameObject().getName(),"Bidding to repair "+merchandiseName);
					}
					else {
						gameHandler.broadcast(character.getGameObject().getName(),"Bidding for "+merchandiseName);
					}
					
					boolean credit = false;
					if (!repair && hostPrefs.hasPref(Constants.SR_ADV_CREDIT) && character.getFame()>0) {
						int ret = JOptionPane.showConfirmDialog(
								new JFrame(),
								"Do you want to buy on credit (pay with fame)?",
								"Buy on Credit",
								JOptionPane.YES_NO_OPTION,JOptionPane.PLAIN_MESSAGE,character.getIcon());
						if (ret == JOptionPane.YES_OPTION) {
							credit = true;
						}
					}
					
					// Determine price, and then verify with player that they want to buy
					realmTable = Meeting.createMeetingTable(
							gameHandler.getMainFrame(),
							character,
							character.getCurrentLocation(),
							trader,
							merchandise,
							null,
							RelationshipType.ALLY);
					((Meeting)realmTable).setSpecificAction("Trade");
					if (credit) {
						((Meeting)realmTable).setCreditFame();
					}
					handleTable();
				}
				else {
					// Log what is being sold
					StringBufferedList sb = new StringBufferedList();
					for(RealmComponent rc : selComponents) {
						sb.append(rc.getGameObject().getName());
					}
					sb.countIdenticalItems();
					gameHandler.broadcast(character.getGameObject().getName(),"Selling to "+trader.getGameObject().getName()+".");
					gameHandler.broadcast(character.getGameObject().getName(),"Attempting to sell: "+sb.toString());
					
					realmTable = Commerce.createCommerceTable(
							gameHandler.getMainFrame(),
							character,
							character.getCurrentLocation(),
							trader,
							selComponents,
							RelationshipType.ALLY,
							hostPrefs);
					((Commerce)realmTable).setSpecificAction("Trade");
					handleTable();
				}
			}
			else {
				completed = false;
			}
		}
		else {
			JOptionPane.showMessageDialog(gameHandler.getMainFrame(),"Nothing to trade!");
			completed = false;
		}
	}

	private boolean handleClericService() {
		if (character.hasCurse(Constants.ASHES)) {
			JOptionPane.showMessageDialog(gameHandler.getMainFrame(),
					"You are cursed by the ASHES curse, and cannot pay the cleric.",
					"No Cleric service possible",
					JOptionPane.INFORMATION_MESSAGE,
					character.getIcon());
			return false;
		}
		RealmComponent rc = RealmComponent.getRealmComponent(character.getGameObject());
		RealmComponentOptionChooser chooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Cancel which Curse, Mesmerize or Spell?",true);
		boolean clericServiceNeeded = false;
		for (String curse:character.getAllCurses()) {
			chooser.addOption(curse,"Remove "+curse+" Curse (5 gold)");
			chooser.addRealmComponentToOption(curse,rc);
			clericServiceNeeded = true;
		}
		SpellMasterWrapper sm = SpellMasterWrapper.getSpellMaster(character.getGameData());
		Collection<SpellWrapper> spells = sm.getAffectingSpells(character.getGameObject());
		if (!spells.isEmpty()) {
			clericServiceNeeded = true;
			for (SpellWrapper spell : spells) {
				chooser.addRealmComponentToOption(spell.getName(),RealmComponent.getRealmComponent(spell.getGameObject()));
			}
		}
		if (!clericServiceNeeded) {
			JOptionPane.showMessageDialog(gameHandler.getMainFrame(),
					"There are no curses, mesmerize effects or spells to cancel.",
					"No Cleric service needed",
					JOptionPane.INFORMATION_MESSAGE,
					character.getIcon());
			return false;
		}
		chooser.setVisible(true);
		RealmComponent selectedRc = chooser.getFirstSelectedComponent();
		String optionKey = chooser.getSelectedOptionKey();
		if (optionKey!=null) {
			if (selectedRc.isSpell()) {
				if (character.getGold()<10) {
					JOptionPane.showMessageDialog(gameHandler.getMainFrame(),
								"You do not have enough gold to cancel a spell.",
								"Not enough gold",
								JOptionPane.INFORMATION_MESSAGE,
								selectedRc.getFaceUpIcon());
					return false;
				}
				character.addGold(-10);
				character.removeCurse(optionKey);
				gameHandler.broadcast(character.getGameObject().getName(),"Canceled the "+optionKey+" spell by the Cleric.");
				return true;
			}
			else if (character.getAllCurses().contains(optionKey)) {
				if (character.getGold()<5) {
					JOptionPane.showMessageDialog(gameHandler.getMainFrame(),
								"You do not have enough gold to cancel a curse or mesmerize effect.",
								"Not enough gold",
								JOptionPane.INFORMATION_MESSAGE,
								character.getIcon());
					return false;
				}
				character.addGold(-5);
				character.removeCurse(optionKey);
				gameHandler.broadcast(character.getGameObject().getName(),"Removed the "+optionKey+" curse by the Cleric.");
				return true;
			}
		}
		return false;
	}

	private void doStealAction() {
		TileLocation tl = character.getCurrentLocation();
		ArrayList<RealmComponent> victims = ClearingUtility.getAllVictimsForStealing(character,tl.clearing);
		
		if (victims.isEmpty()) {
			result = "Nobody to steal from.";
			completed = true;
			QuestRequirementParams params = new QuestRequirementParams();
			params.actionType = CharacterActionType.Stealing;
			if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
				gameHandler.updateGlobalChat();
			}
			return;
		}	
		RealmComponentOptionChooser chooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Select victim to steal from:",false);
		for (RealmComponent rc:victims) {
			chooser.addRealmComponent(rc,rc.getGameObject().getName());
		}
		chooser.setVisible(true);
		RealmComponent victim = chooser.getFirstSelectedComponent();
		realmTable = new StealAttempt(gameHandler.getMainFrame(),victim);
		handleTable();
		QuestRequirementParams params = new QuestRequirementParams();
		params.actionType = CharacterActionType.Stealing;
		if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
			gameHandler.updateGlobalChat();
		}
	}

	private void doRestAction() {
		if (character.hasCurse(Constants.ILL_HEALTH)) {
			result = "Cannot REST with ILL HEALTH curse.";
		}
		else if (character.isTransmorphed()) {
			result = "Cannot REST while transmorphed.";
		}
		else {
			ArrayList<CharacterActionChitComponent> restChoices = character.getRestableChits();

			// UN-STACKING: a stacked Rest (count > 1, built in RealmTurnPanel.initActionRow()) is one
			// ActionRow, so process()'s pre-phase gate and triggerPostPhase() otherwise fire only ONCE
			// for the whole stack. When a reactor needs a decision between rests, split off a single
			// rest now and re-queue the remainder as a new ActionRow (its own process() re-evaluates
			// fresh, so the stack still resolves in one dialog whenever nobody needs to react).
			// This applies WHETHER OR NOT there are restable chits: a stack of no-op rests (nothing to
			// recover) must still un-split, so each individual no-op rest is its own phase and gets its
			// own pre/post reaction windows — previously this lived inside the has-chits branch, so
			// no-op rests ganged into one phase and skipped the between-rest reaction dialogs.
			boolean blockRestAction = false;
			if (RealmUtility.willBeBlocked(character,isFollowing,false)) {
				blockRestAction = true;
			}
			else if (count > 1) {
				TileLocation current = character.getCurrentLocation();
				if (!character.isMinion() && current != null && current.isInClearing()) {
					// Post-phase: a reacting character needs a decision after each rest.
					boolean postPhaseNeeded = !getPostPhaseParticipants(character, gameHandler, current).isEmpty();
					// Pre-phase: an active follower with Reactions ON must get the stop-following
					// opportunity before each rest phase.
					boolean followerPrePhaseNeeded = character.getActionFollowers().stream()
							.anyMatch(CharacterWrapper::isReacting);
					if (postPhaseNeeded || followerPrePhaseNeeded) {
						blockRestAction = true;
					}
				}
			}
			if (blockRestAction) {
				// Make this one 1 phase, and then split any remaining count into a new action row.
				int newCount = count-1;
				count = 1;
				if (newCount>0) {
					newAction = makeCopy();
					newAction.setCount(newCount);
				}
			}

			if (!restChoices.isEmpty()) { // has to be chits to rest!
				bonusCount = character.getRestBonus(count);
				ChitRestManager rester = new ChitRestManager(gameHandler.getMainFrame(),character,count+bonusCount);
				rester.setVisible(true);
				if (rester.isFinished()) {
					result = "Rested "+(count+bonusCount)+" asterisk"+((count+bonusCount)==1?"":"s");

					QuestRequirementParams params = new QuestRequirementParams();
					params.actionType = CharacterActionType.Rest;
					if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
						gameHandler.updateGlobalChat();
					}
				}
				else {
					// Cancelled!
					completed = false;
				}
			}
			else {
				if (character.hasCurse(Constants.WITHER) && character.getFatiguedChits().size()>0) {
					result = "Unable to rest fully, due to WITHER curse.";
				}
				else {
					result = "You are fully rested.";
					QuestRequirementParams params = new QuestRequirementParams();
					params.actionType = CharacterActionType.Rest;
					if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
						gameHandler.updateGlobalChat();
					}
				}
			}
		}
	}

	private void doHealAction() {
		// Select a character in the same clearing that has wounds/fatigue, and does not have ILL_HEALTH, or is transmorphed
		TileLocation current = character.getCurrentLocation();
		ArrayList<RealmComponent> canBeHealed = new ArrayList<>();
		for (RealmComponent rc:current.clearing.getClearingComponents()) {
			if (rc.isCharacter()) {
				if (!rc.getGameObject().equals(character.getGameObject())) { // can't be you!
					CharacterWrapper aCharacter = new CharacterWrapper(rc.getGameObject());
					if (!aCharacter.hasCurse(Constants.ILL_HEALTH) && !aCharacter.isTransmorphed()) {
						if (aCharacter.getRestableChits().size()>0) {
							canBeHealed.add(rc);
						}
					}
				}
			}
		}
		
		if (canBeHealed.size()>0) {
			RealmComponentOptionChooser chooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Who will you heal?",true);
			chooser.addRealmComponents(canBeHealed,false);
			chooser.setVisible(true);
			if (chooser.getSelectedText()!=null) {
				RealmComponent rc = chooser.getFirstSelectedComponent();
				CharacterWrapper aCharacter = new CharacterWrapper(rc.getGameObject());
				ChitRestManager rester = new ChitRestManager(gameHandler.getMainFrame(),aCharacter,1);
				rester.setVisible(true);
				if (rester.isFinished()) {
					result = "Healed the "+aCharacter.getGameObject().getName()+" 1 asterisk.";
				}
				else {
					// Cancelled!
					completed = false;
				}
			}
		}
		else {
			result = "no one to heal";
		}
		
		QuestRequirementParams params = new QuestRequirementParams();
		params.actionType = CharacterActionType.Heal;
		if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
			gameHandler.updateGlobalChat();
		}
	}

	public static RealmComponentOptionChooser alertChooser(CharacterWrapper character, RealmGameHandler gameHandler) {
		RealmComponentOptionChooser chooser = null;
		// Player chooses from all inactive weapons and spell chits
		ArrayList<ChitComponent> alertChoices = new ArrayList<>();
		Collection<CharacterActionChitComponent> c = character.getActiveChits();
		for (CharacterActionChitComponent chit : c) {
			if (chit.isMagic() || chit.isFightAlert()) {
				alertChoices.add(chit);
			}
		}
		ArrayList<WeaponChitComponent> weapons = character.getActiveWeapons();
		if (weapons!=null && !weapons.isEmpty()) {
			if (character.affectedByKey(Constants.DUAL_WIELDING_ALERT)) {
				for (WeaponChitComponent weapon : weapons) {
					alertChoices.add(weapon);
				}
			}
			else {
				alertChoices.add(weapons.get(0));
			}
		}
		if (alertChoices.size()<1) {
			return null;
		}
		
		chooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Alert which?",true);
		int keyN = 0;
		for (RealmComponent rc : alertChoices) {
			if (rc.isWeapon()) {
				// Add both sides of weapon, if any
				WeaponChitComponent weapon = (WeaponChitComponent)rc;
				String key = "a"+(keyN++);
				chooser.addOption(key,"Alert");
				chooser.addRealmComponentToOption(key,weapon,weapon.isAlerted()?RealmComponentOptionChooser.DisplayOption.Normal:RealmComponentOptionChooser.DisplayOption.Flipside);
				key = "u"+(keyN++);
				chooser.addOption(key,"Unalert");
				chooser.addRealmComponentToOption(key,weapon,weapon.isAlerted()?RealmComponentOptionChooser.DisplayOption.Flipside:RealmComponentOptionChooser.DisplayOption.Normal);
			}
			else {
				String key = "k"+(keyN++);
				chooser.addOption(key,"Alert");
				chooser.addRealmComponentToOption(key,rc);
			}
		}
		
		return chooser;
	}

	public static RealmComponent alertChosenObject(CharacterWrapper character, RealmComponentOptionChooser chooser) {
		RealmComponent rc = chooser.getFirstSelectedComponent();
		if (rc.isWeapon()) {
			boolean alert = chooser.getSelectedOptionKey().startsWith("a");
			((WeaponChitComponent)rc).setAlerted(alert);
		}
		else {
			CharacterActionChitComponent chit = (CharacterActionChitComponent)rc;
			if (chit.isFightAlert()) {
			chit.makeFatigued(); // fatigues instantly
				character.getGameObject().setThisAttribute(Constants.ENHANCED_VULNERABILITY,chit.getFightAlertVulnerability());
			}
			else {
				chit.makeAlerted();
			}
		}
		return rc;
	}

	/**
	 * Performs a Peer-only search for the given follower reacting to a guide's HIDE action.
	 * Always returns a non-null result string (either the table result or an error message).
	 */
	public static String doPeerSearchFor(CharacterWrapper character, RealmGameHandler gameHandler) {
		if (character.hasCurse(Constants.EYEMIST)) return "Cannot PEER with EYEMIST curse.";
		if (!character.canPeer()) return "Cannot PEER.";
		RealmCalendar cal = RealmCalendar.getCalendar(gameHandler.getClient().getGameData());
		if (cal.isPeerDisabled(character.getCurrentMonth())) return "Peer is disabled this month.";
		HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(gameHandler.getClient().getGameData());
		RealmTable peerTable = hostPrefs.hasPref(Constants.FE_SEARCH_TABLES)
				? RealmTable.peer1ed(gameHandler.getMainFrame(), null)
				: RealmTable.peer(gameHandler.getMainFrame(), null);
		character.markAllInventoryNotNew();
		DieRoller roller = DieRollBuilder.getDieRollBuilder(gameHandler.getMainFrame(), character).createRoller(peerTable);
		String message = peerTable.apply(character, roller);
		return peerTable.getTableName(false) + (message != null ? " - " + message : "");
	}

	private void doAlertAction() {
		if (character.hasMesmerizeEffect(Constants.TIRED)) {
			result = "Cannot ALERT while tired.";
			return;
		}
		
		RealmComponentOptionChooser chooser = alertChooser(character, gameHandler);
		
		if (chooser!=null) {
			chooser.setVisible(true);
			if (chooser.getSelectedText()!=null) {
				RealmComponent rc = alertChosenObject(character, chooser);
				
				result = "alerted "+rc.getGameObject().getName();				
				
				QuestRequirementParams params = new QuestRequirementParams();
				params.actionType = CharacterActionType.Alert;
				if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
					gameHandler.updateGlobalChat();
				}
				
				gameHandler.updateCharacterFrames();
			}
			else {
				if (isFollowing) {
					int ret = JOptionPane.showConfirmDialog(
							gameHandler.getMainFrame(),
							"Do you want to skip the ALERT action?",
							"ALERT is optional for followers",
							JOptionPane.YES_NO_OPTION);
					if (ret==JOptionPane.YES_OPTION) {
						cancelled = true;
						return;
					}
				}
				completed = false;
				return;
			}
		}
		else {
			result = "nothing to alert";
			QuestRequirementParams params = new QuestRequirementParams();
			params.actionType = CharacterActionType.Alert;
			if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
				gameHandler.updateGlobalChat();
			}
		}
	}

	private void doRepairAction() {
		ArrayList<ArmorChitComponent> damagedArmor = new ArrayList<>();
		for(GameObject go:character.getInventory()) {
			RealmComponent rc = RealmComponent.getRealmComponent(go);
			if (rc.isArmor()) {
				ArmorChitComponent armor = (ArmorChitComponent)rc;
				if (armor.isDamaged()) {
					damagedArmor.add(armor);
				}
			}
		}
		
		if (damagedArmor.size()>0) {
			RealmComponentOptionChooser chooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Repair which?",true);
			chooser.addRealmComponents(damagedArmor,false);
			chooser.setVisible(true);
			if (chooser.getSelectedText()!=null) {
				ArmorChitComponent armor = (ArmorChitComponent)chooser.getFirstSelectedComponent();
				armor.setIntact(true);
				result = "repaired "+armor.getGameObject().getName();
				gameHandler.updateCharacterFrames();
			}
		}
		else {
			result = "nothing to repair";
		}
		QuestRequirementParams params = new QuestRequirementParams();
		params.actionType = CharacterActionType.Repair;
		if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
			gameHandler.updateGlobalChat();
		}
	}

	private void doHireAction() {
		// Player chooses from native groups, and then gets to bid on lowest ranked native
		
		// hire_type=single or group
		// If "group", hire highest number first, down to HQ last (HQ is essentially 0)
		// HIRE same as TRADE, only the merchandise is the natives themselves
		// Term of hire is fourteen days, or until the character is killed
		TileLocation tl = character.getCurrentLocation();
		ArrayList<RealmComponent> hireables = ClearingUtility.getAllHireables(character,tl.clearing);
		HashLists<String, RealmComponent> hash = RealmUtility.hashNativesByGroupName(hireables);
		if (hash.size()>0) {
			RealmComponentOptionChooser chooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Hire which?",true);
			chooser.setButtonTextPosition(SwingConstants.CENTER,SwingConstants.BOTTOM);
			//chooser.setForceColumns(1);
			chooser.setFillByRow(false);
			chooser.setSortBiggestFirst(true);
			for (String groupName : hash.keySet()) {
				ArrayList<RealmComponent> list = hash.getList(groupName);
				Collections.sort(list,new Comparator<RealmComponent>() {
					public int compare(RealmComponent o1,RealmComponent o2) {
						String rs1 = o1.getGameObject().getThisAttribute("rank");
						if (rs1==null) rs1 = "0";
						Integer rank1 = "HQ".equals(rs1)?Integer.valueOf(0):Integer.parseInt(rs1);
						
						String rs2 = o2.getGameObject().getThisAttribute("rank");
						if (rs2==null) rs2 = "0";
						Integer rank2 = "HQ".equals(rs2)?Integer.valueOf(0):Integer.parseInt(rs2);
						
						return rank1.compareTo(rank2);
					}
				});
				int basePrice;
				ChitComponent last = (ChitComponent)list.get(list.size()-1);
				if ("group".equals(last.getGameObject().getThisAttribute("hire_type")) || last.isMonster()) {
					// Add the whole group if hire_type is group, or we are referring to monsters
					String option = chooser.generateOption(StringUtilities.capitalize(groupName));
					basePrice = 0;
					int rehire = 0;
					int newhire = 0;
					for (RealmComponent rc : list) {
						if (rc.getOwnerId()==null) newhire++; else rehire++;
						chooser.addRealmComponentToOption(option,rc);
						basePrice += rc.getGameObject().getThisInt("base_price");
					}
					String prefix = "Hire ";
					if (rehire>0) {
						if (newhire==0) {
							prefix = "Rehire ";
						}
						else {
							prefix = "Hire (some rehire) ";
						}
					}
					String postfix = "";
					if (last.isMonster() && list.size()>1) {
						postfix = "s";
					}
					if (character.hasActiveInventoryThisKeyAndValue(Constants.HALF_PRICE,groupName)) {
						basePrice >>= 1;
					}
					chooser.addOption(option,prefix+StringUtilities.capitalize(groupName)+postfix+" (base: "+basePrice+" gold)");
				}
				else { // hire_type=="single" or a traveler
					// Add only the last unhired member of the group
					// Add all the hired natives (one at a time)
					last = null;
					for (RealmComponent rc : list) {
						if (rc.getOwnerId()==null) {
							last = (ChitComponent)rc;
						}
						else {
							// Re-hire
							String option = chooser.generateOption(StringUtilities.capitalize(groupName));
							chooser.addRealmComponentToOption(option,rc);
							basePrice = rc.getGameObject().getThisInt("base_price");
							chooser.addOption(option,"Rehire "+StringUtilities.capitalize(groupName)+" (base: "+basePrice+" gold)");
						}
					}
					if (last!=null) {
						// New hire single
						String option = chooser.generateOption(StringUtilities.capitalize(groupName));
						chooser.addRealmComponentToOption(option,last);
						if (last.getGameObject().hasThisAttribute(Constants.HIRE_WITH_CHIT)) {
							String chitAmount = last.getGameObject().getThisAttribute(Constants.HIRE_WITH_CHIT);
							if (chitAmount == "") chitAmount = "1";
							chooser.addOption(option,"Hire "+StringUtilities.capitalize(groupName)+" (price: "+chitAmount+" chit(s))");
						}
						else {
							basePrice = last.getGameObject().getThisInt("base_price");
							if (character.hasActiveInventoryThisKeyAndValue(Constants.HALF_PRICE,groupName)) {
								basePrice >>= 1;
							}
							chooser.addOption(option,"Hire "+StringUtilities.capitalize(groupName)+" (base: "+basePrice+" gold)");
						}
					}
				}
			}
			
			chooser.addOption("none","Cancel Hire");
			chooser.setVisible(true);
			String selText = chooser.getSelectedText();
			if (selText!=null) {
				if ("Cancel Hire".equals(selText)) {
					result = "Cancelled Hire";
					return;
				}
				ArrayList<RealmComponent> list = new ArrayList<>(chooser.getSelectedComponents());
				ChitComponent last = (ChitComponent)list.get(list.size()-1);
				
				boolean credit = false;
				HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(character.getGameData());
				if (hostPrefs.hasPref(Constants.SR_ADV_CREDIT) && !last.isTraveler() && character.getFame()>0) {
					int ret = JOptionPane.showConfirmDialog(
							new JFrame(),
							"Do you want to hire on credit (pay with fame)?",
							"Hire on Credit",
							JOptionPane.YES_NO_OPTION,JOptionPane.PLAIN_MESSAGE,character.getIcon());
					if (ret == JOptionPane.YES_OPTION) {
						credit = true;
					}
				}
				
				// Now we have the group to hire.  Need to do the Meeting table...
				realmTable = Meeting.createMeetingTable(
						gameHandler.getMainFrame(),
						character,
						character.getCurrentLocation(),
						last,
						null,
						list,
						last.isTraveler()?RelationshipType.NEUTRAL:RelationshipType.ALLY);
				((Meeting)realmTable).setSpecificAction("Hire");
				if (credit) {
					((Meeting)realmTable).setCreditFame();
				}
				
				if (last.isTraveler()) {
					// No need to roll for travelers
					((Meeting)realmTable).hiringNatives(character,1);
				}
				else {
					handleTable();
				}
				
				if (!negate) {
					QuestRequirementParams params = new QuestRequirementParams();
					params.actionType = CharacterActionType.Hire;
					if (realmTable!=null && ((Meeting)realmTable).getSucessfullyHiredGroup()!=null) {
						for (RealmComponent hired : ((Meeting)realmTable).getSucessfullyHiredGroup()) {
							params.objectList.add(hired.getGameObject());
						}
					}
					if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
						gameHandler.updateGlobalChat();
					}
				}
			}
			else {
				completed = false;
			}
		}
		else {
			result = "Nobody to hire";
		}
		
		if (!negate) {
			QuestRequirementParams params = new QuestRequirementParams();
			params.actionType = CharacterActionType.Hire;
			if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
				gameHandler.updateGlobalChat();
			}
		}
	}

	/**
	 * Returns the target clearing for an enchant action. Defaults to the character's current
	 * clearing; if the character has PeerAny, prompts them to choose any clearing on the map.
	 */
	public static TileLocation getTargetClearingForSpellAction(CharacterWrapper character, RealmGameHandler gameHandler) {
		TileLocation targetClearing = character.getCurrentLocation();
		if (character.getPeerAny()) {
			CenteredMapView.getSingleton().setMarkClearingAlertText("Enchant in which clearing?");
			CenteredMapView.getSingleton().markAllClearings(true);
			TileLocationChooser chooser = new TileLocationChooser(gameHandler.getMainFrame(),CenteredMapView.getSingleton(),targetClearing);
			chooser.setVisible(true);
			CenteredMapView.getSingleton().markAllClearings(false);
			targetClearing = chooser.getSelectedLocation();
		}
		return targetClearing; 
	}

	private void doSpellAction() {
		if (character.hasMesmerizeEffect(Constants.SAPPED)) {
			result = "Cannot ENCHANT while sapped.";
			return;
		}
		
		TileLocation targetClearing = getTargetClearingForSpellAction(character, gameHandler);
		doSpellAction(character.getInfiniteColorSources(),targetClearing);
	}

	public static RealmComponentOptionChooser enchantChooser(CharacterWrapper character, RealmGameHandler gameHandler, TileLocation targetClearing, Collection<ColorMagic> colorMagicSources) {
		// SPX actions are ignored.  Need to ask player if they want to enchant a chit, or a tile.
		// The tile option would only be available if the conditions are right (right color/invocation combination available)		
		ArrayList<MagicChit> enchantable = new ArrayList<>();
		
		// Chits
		ArrayList<CharacterActionChitComponent> enchantableChits = character.getEnchantableChits();
		Collections.sort(enchantableChits);
		enchantable.addAll(enchantableChits);
		
		HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(gameHandler.getClient().getGameData());
		if (hostPrefs.hasPref(Constants.OPT_ENHANCED_ARTIFACTS) || character.affectedByKey(Constants.ENHANCED_ARTIFACTS)) {
			// Enchantable Artifacts and Books
			for(GameObject item:character.getActiveInventory()) {
				RealmComponent rc = RealmComponent.getRealmComponent(item);
				if (rc.isMagicChit()) {
					MagicChit mc = (MagicChit)rc;
					if (mc.isEnchantable()) {
						enchantable.add(mc);
					}
				}
			}
		}
	
		ArrayList<RealmComponent[]> tileEnchantableSets = new ArrayList<>(); // CharacterChitActionComponent[] set
		// Determine if any of the color magic (infinite sources first) are available to enchant the tile
		for (MagicChit chit:enchantable) {
			for (ColorMagic infiniteSource : colorMagicSources) {
				if (chit.compatibleWith(infiniteSource)) {
					// Create a set of one (no need to use up your own color magic when there is an infinite source!)
					RealmComponent[] set = new RealmComponent[2];
					set[0] = (RealmComponent)chit;
					set[1] = targetClearing.tile;
					tileEnchantableSets.add(set);
					break; // no need to keep searching infinite sources!  Any one is good enough.
				}
			}
		}
		// check own color chits (player may not want to use infinite source if it uses the wrong chit!)
		ArrayList<MagicChit> colorMagicChits = new ArrayList<>();
		if ((!hostPrefs.hasPref(Constants.FE_STEEL_AGAINST_MAGIC) && !character.affectedByKey(Constants.STAFF_RESTRICTED_SPELLCASTING)) || character.hasOnlyStaffAsActivatedWeapon()) {
			colorMagicChits.addAll(character.getColorChits());
		}
		if (hostPrefs.hasPref(Constants.OPT_ENHANCED_ARTIFACTS)) {
			// Artifacts and Books enchanted into color
			for(GameObject item:character.getActiveInventory()) {
				RealmComponent rc = RealmComponent.getRealmComponent(item);
				if (rc.isMagicChit()) {
					MagicChit mc = (MagicChit)rc;
					if (mc.isColor()) {
						colorMagicChits.add(mc);
					}
				}
			}
		}
		for (MagicChit chit:enchantable) {
			for (MagicChit colorChit:colorMagicChits) {
				ColorMagic consumableSource = colorChit.getColorMagic();
				if (chit.compatibleWith(consumableSource)) {
					// Create a set of one (no need to use up your own color magic when there is an infinite source!)
					RealmComponent[] set = new RealmComponent[3];
					set[0] = (RealmComponent)chit;
					set[1] = (RealmComponent)colorChit;
					set[2] = targetClearing.tile;
					tileEnchantableSets.add(set);
					// find all possible combinations!
				}
			}
		}		
		for (GameObject treasure:character.getActiveInventory()) {
			if (treasure.hasThisAttribute(Constants.RING) && !treasure.hasThisAttribute(Constants.RING_USED)) {
				if (treasure.hasThisAttribute(SpellWrapper.INCANTATION_TIE)) {
					continue; // tied up treasures cannot be used again
				}
				MagicChit treasureChit = (MagicChit)RealmComponent.getRealmComponent(treasure);
				if (!treasureChit.isColor()) {
					for (ColorMagic infiniteSource : colorMagicSources) {
						if (treasureChit.compatibleWith(infiniteSource)) {
							// Create a set of one (no need to use up your own color magic when there is an infinite source!)
							RealmComponent[] set = new RealmComponent[2];
							set[0] = (RealmComponent)treasureChit;
							set[1] = targetClearing.tile;
							tileEnchantableSets.add(set);
							break; // no need to keep searching infinite sources!  Any one is good enough.
						}
					}
					for (MagicChit colorChit:colorMagicChits) {
						ColorMagic consumableSource = colorChit.getColorMagic();
						if (treasureChit.compatibleWith(consumableSource)) {
							RealmComponent[] set = new RealmComponent[3];
							set[0] = RealmComponent.getRealmComponent(treasure);
							set[1] = (RealmComponent)colorChit;
							set[2] = targetClearing.tile;
							tileEnchantableSets.add(set);
						}
					}
				}
			}
		}
			
		RealmComponentOptionChooser compChooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Enchant which?",true);
		int keyN = 0;
		for (MagicChit magicChit : enchantable) {
			RealmComponent chit = (RealmComponent)magicChit;
			String key = "k"+(keyN++);
			if (chit.isActionChit()) {
				compChooser.addOption(key,"MAGIC Chit");
			}
			else {
				compChooser.addOption(key,"Artifact/Book");
			}
			compChooser.addRealmComponentToOption(key,chit);
		}
		for (RealmComponent[] chit : tileEnchantableSets) {
			String key = "k"+(keyN++);
			compChooser.addOption(key,"Tile");
			for (int n=0;n<chit.length;n++) {
				compChooser.addRealmComponentToOption(key,chit[n]);
			}
		}
		return compChooser;
	}

	public static String enchantTileOrChit(CharacterWrapper character, RealmComponentOptionChooser compChooser, String text, TileLocation targetClearing, RealmGameHandler gameHandler) {
		String result = "";
		if ("Tile".equals(text)) {
			// enchant a tile
			TileComponent tile = targetClearing.tile;
			tile.flip();
			result = "enchanted "+tile.getTileName();
			// fatigue the chit(s) used to do it
			Collection<RealmComponent> chits = compChooser.getSelectedComponents();
			for (RealmComponent rc : chits) {
				if (rc.isMagicChit() && !character.affectedByKey(Constants.TALISMAN)) {
					MagicChit chit = (MagicChit)rc;
					if (chit.isColor()) { // Only fatigue the color chit - not the incantation
						chit.makeFatigued();
						RealmUtility.reportChitFatigue(character,chit,"Fatigued color chit: ");
					}
				}
				if (rc.getGameObject().hasThisAttribute(Constants.RING)) {
					rc.getGameObject().setThisAttribute(Constants.RING_USED);
				}
			}
			gameHandler.updateCharacterFrames();
			gameHandler.broadcastMapReplot();
			
			QuestRequirementParams params = new QuestRequirementParams();
			params.actionType = CharacterActionType.Enchant;
			params.actionName = RealmComponent.TILE;
			params.objectList.add(tile.getGameObject());
			if (character.testQuestRequirements(gameHandler.getMainFrame(), params)) {
				gameHandler.updateGlobalChat();
			}
		}
		else {
			// enchant a chit
			MagicChit chit = (MagicChit)compChooser.getFirstSelectedComponent();
			if (chit!=null) {
				RealmUtility.enchantChit(gameHandler.getMainFrame(),chit);
				
				result = "enchanted "+chit.getGameObject().getName();
				gameHandler.updateCharacterFrames();
				
				QuestRequirementParams params = new QuestRequirementParams();
				params.actionType = CharacterActionType.Enchant;
				params.actionName = "chit";
				character.testQuestRequirements(gameHandler.getMainFrame(),params);
			}// this shouldn't happen
		}
		return result;
	}

	private void doSpellAction(Collection<ColorMagic> colorMagicSources,TileLocation targetClearing) {
		RealmComponentOptionChooser compChooser = enchantChooser(character, gameHandler, targetClearing, colorMagicSources);
		if (compChooser.hasOptions()) {
			compChooser.setVisible(true);
			String text = compChooser.getSelectedText();
			if (text!=null) {
				result = enchantTileOrChit(character, compChooser, text, targetClearing, gameHandler);
			}
			else {
				completed = false;
				return;
			}
		}
		else {
			result = "nothing to enchant";
			QuestRequirementParams params = new QuestRequirementParams();
			params.actionType = CharacterActionType.Enchant;
			if (character.testQuestRequirements(gameHandler.getMainFrame(), params)) {
				gameHandler.updateGlobalChat();
			}
		}
	}

	private void doEnhancedPeerAction() {
		if (character.isMinion()) {
			location = character.getCurrentLocation();
		}
		// Player peers into clearing
		if (location.clearing != null) {
			// clearing might NOT be on the same side, if a tile flipped somewhere, so update it here
			location.clearing = location.clearing.correctSide();
			realmTable = new EnhancedPeer(gameHandler.getMainFrame(),location.clearing);
			handleTable();
		}
	}

	private void doFlyAction() {
		TileLocation current = character.getCurrentLocation();
		
		// Before starting, make sure that you aren't "lost in the maze" (expansion 1)
		RealmComponent discoverToLeave = ClearingUtility.findDiscoverToLeaveComponent(current,character);
		if (discoverToLeave!=null) {
			JOptionPane.showMessageDialog(gameHandler.getMainFrame(),"You are trapped in the "+discoverToLeave.getGameObject().getName()+"! MOVE is cancelled.",
					"Trapped!",JOptionPane.PLAIN_MESSAGE,discoverToLeave.getFaceUpIcon());
			cancelled = true;
			return;
		}
		
		character.checkForLostInTheMaze(current); // Lost in the Maze rule for Super Realm
		if (character.getGameObject().hasThisAttribute(Constants.LOST_IN_THE_MAZE) && !character.affectedByKey(Constants.REALM_MAP)) {
			doMoveAction();
			return;
		}
		
		boolean violentWinds = false;
		if (current.tile.getGameObject().hasThisAttribute(Constants.EVENT_VIOLENT_WINDS)) {
			violentWinds = true;
			if (!current.isFlying() || character.hasDoneActionsToday()) {
				JOptionPane.showMessageDialog(gameHandler.getMainFrame(),"You cannot fly as Violent Winds are blowing! MOVE is cancelled",
						"Violent Winds Event",JOptionPane.PLAIN_MESSAGE);
				cancelled = true;
				return;
			}
		}
		
		// First, make sure Flying is a possibility - otherwise BLOCK character..? See Rule 47.2
		ArrayList<StrengthChit> flyStrengthChits = character.getFlyStrengthChits(true);
		boolean startedBetweenTiles = current.isBetweenTiles();
		if (current.isFlying() && (startedBetweenTiles || current.isTileOnly())) {
			// Must be able to fly
			flyStrengthChits.add(0,new StrengthChit(null,new Strength("T"),new Speed(0))); // this will ALWAYS be the strongest chit, so add it first
		}
		if (flyStrengthChits.isEmpty()) {
			result = "Unable to fly.";
			cancelled = true;
			return;
		}
		
		// Strip out any chits that aren't strong enough to support character
		Strength vul = character.getVulnerability();
		ArrayList<StrengthChit> strongEnough = new ArrayList<>();
		for (StrengthChit sc:flyStrengthChits) {
			if (sc.getStrength().strongerOrEqualTo(vul)) {
				strongEnough.add(sc);
			}
		}
		
		// Make sure Character is not too heavy
		if (strongEnough.isEmpty()) {
			result = "Too heavy to fly.";
			cancelled = true;
			return;
		}
		
		flyStrengthChits = strongEnough;
		
		// Make sure intended target tile for flying is possible (might not be if a previously recorded move is invalid!)
		ArrayList<TileComponent> allAvailableTiles = new ArrayList<>(current.tile.getAllAdjacentTiles());
		allAvailableTiles.add(current.tile);
		if (!allAvailableTiles.contains(location.tile)) {
			result = "Target tile too far away.";
			cancelled = true;
			return;
		}
		
		// Choose a fly chit (if necessary)
		StrengthChit flyStrengthChit = null;
		RealmComponentOptionChooser chooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Choose a FLY chit:",true);
		for (StrengthChit sc:flyStrengthChits) {
			if (sc.getGameObject()==null) {
				flyStrengthChit = sc;
				break;
			}
			chooser.addRealmComponent(sc.getRealmComponent());
		}
		Fly fly = null;
		if (flyStrengthChit==null) {
			chooser.setVisible(true);
			RealmComponent rc = chooser.getFirstSelectedComponent();
			if (rc==null) {
				// cancelled allows you to back out
				completed = false;
				return;
			}
			fly = new Fly(rc);
		}
		else {
			fly = new Fly(flyStrengthChit);
		}
		
		// Next, drop all items heavier than the fly chit, AND any horses, regardless of weight
		if (!current.isBetweenTiles()) {
			ArrayList<GameObject> toDrop = RealmUtility.dropNonFlyableStuff(gameHandler.getMainFrame(),character,fly,current);
			if (toDrop==null) {
				completed = false;
				return;
			}
			for (GameObject item:toDrop) {
				gameHandler.broadcast(character.getGameObject().getName(),item.getName()+" was left behind!");
			}
		}
		
		HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(character.getGameObject().getGameData());
		if (hostPrefs.hasPref(Constants.SR_ADV_GROUNDED_MISSIONS_AND_TASKS)) {
			for (GameObject item:character.getInventory()) {
				if (RealmComponent.getRealmComponent(item).isGoldSpecial()) {
					GoldSpecialChitComponent gs = (GoldSpecialChitComponent)RealmComponent.getRealmComponent(item);
					if (gs.isMission() || gs.isTask()) {
						gs.expireEffect(character);
						character.addFailedGoldSpecial(gs);
						TreasureUtility.doDrop(character,item,gameHandler.getUpdateFrameListener(),false);
						
						QuestRequirementParams qp = new QuestRequirementParams();
						qp.actionName = item.getName();
						qp.actionType = CharacterActionType.AbandonMissionCampaign;
						qp.targetOfSearch = gs.getGameObject();
						if (character.testQuestRequirements(gameHandler.getMainFrame(),qp)) {
							gameHandler.updateGlobalChat();
						}
					}
				}
			}
		}
		
		// Good.  Flying is possible, and will happen.  Check to see if we are using up a FLY chit.
		if (fly!=null) {
			fly.useFly();
		}
		
		// Player is moved to new location
		if (location != null) {
			character.moveToLocation(gameHandler.getMainFrame(),location);
			result = "Flew to tile.";
			if (violentWinds || startedBetweenTiles) {
				character.land(gameHandler.getMainFrame());
				result = "Flew to tile and landed.";
			}
			if (gameHandler.isOption(RealmSpeakOptions.MAP_FOLLOW_CHARACTER)) {
				gameHandler.getInspector().getMap().centerOn(character.getCurrentLocation());
			}
			
			QuestRequirementParams params = new QuestRequirementParams();
			params.actionType = CharacterActionType.Fly;
			if (character.testQuestRequirements(gameHandler.getMainFrame(),params)) {
				gameHandler.updateGlobalChat();
			}
			
			gameHandler.updateCharacterFrames();
			
			// Character's do not stay hidden when they fly
			if (character.isHidden()) {
				character.setHidden(false);
			}
			
			if (fly!=null&&fly.mustLand()) {
				character.land(gameHandler.getMainFrame());
			}
			
			// Followers shouldn't follow here, unless they can fly, or they are a familiar
			for (CharacterWrapper follower : character.getActionFollowers()) {
				if (follower.mustFly() || follower.isFamiliar()) {
					follower.moveToLocation(gameHandler.getMainFrame(),location);
					if (follower.isHidden()) {
						follower.setHidden(false);
					}
				}
				else {
					// PCT-Flow: step 6.iv-vi (Batch-NLF-In) — follower can't fly with the guide. See
					// Phasing_Character_Turn_Flow.txt.
					// Runs during dispatch, before this phase's addActionPhasePerformedToday() increment,
					// so stamp with +1 (same reasoning as the doMoveAction() encumbered/walking-woods sites).
					follower.markReleasedFromGuide(character, character.getNumberOfPerformedActionPhasesToday()+1);
					character.removeActionFollower(follower,null,null);
				}
			}
		}
		else {
			// this should never happen
			throw new IllegalStateException("null location during ActionRow.process!");
		}
	}

	private void doRemoteSpellAction() {
		Collection<ColorMagic> colorSources = character.getInfiniteColorSources();
		colorSources.addAll(location.clearing.getAllSourcesOfColor(true));
		doSpellAction(colorSources,location);
	}

	private void doCacheAction() {
		RealmComponent charRc = RealmComponent.getRealmComponent(character.getGameObject());
		RealmComponentOptionChooser chooser = new RealmComponentOptionChooser(gameHandler.getMainFrame(),"Select cache:",true);
		TileLocation tl = character.getCurrentLocation();
		if (tl.isInClearing()) {
			// Add an option to open a new cache
			chooser.generateOption("New CACHE");
			
			// Add all existing caches in clearing
			for (RealmComponent rc : tl.clearing.getClearingComponents()) {
				if (rc.isCacheChit()) {
					if (rc.getOwner()==charRc) { // Only the individual that created the cache can open it!
						String key = chooser.generateOption("Open");
						chooser.addRealmComponentToOption(key, rc);
					}
				}
			}
			
			chooser.setVisible(true);
			String sel = chooser.getSelectedText();
			if (sel!=null) {
				CacheChitComponent cache;
				if (sel.startsWith("New")) {
					// New CACHE
					GameObject go = character.getGameObject().getGameData().createNewObject();
					int num = character.getNextCacheNumber();
					go.setName(character.getGameObject().getName()+Constants.CACHE_NAME+num);
					go.setThisAttribute(RealmComponent.CACHE_CHIT);
					character.addTreasureLocationDiscovery(go.getName());
					go.setThisAttribute("clearing",tl.clearing.getNumString());
					go.setThisAttribute(RealmComponent.TREASURE_LOCATION,character.getGameObject().getName());
					go.setThisAttribute("cache_number",num);
					go.setThisAttribute("discovery");
					go.setThisAttribute("chit");
					
					// These attributes will enable the cache to appear on the setup card
					HostPrefWrapper hostPrefs = HostPrefWrapper.findHostPrefs(go.getGameData());
					go.setThisAttribute("ts_section","zcache"); // z so that it sorts to the end
					go.setThisAttribute("ts_color","gold");
					go.setThisKeyVals(hostPrefs.getGameKeyVals());
					go.setThisAttribute("ts_cansee",character.getPlayerName());
					if (character.getGameObject().hasThisAttribute(Constants.BOARD_NUMBER)) {
						// Might as well put the B character caches on the B setup card, and so on.
						go.setThisAttribute(Constants.BOARD_NUMBER,character.getGameObject().getThisAttribute(Constants.BOARD_NUMBER));
					}
					
					cache = (CacheChitComponent)RealmComponent.getRealmComponent(go);
					cache.setOwner(RealmComponent.getRealmComponent(character.getGameObject()));
					cache.setFaceUp();
					tl.clearing.add(go,null);
				}
				else {
					// Existing CACHE
					cache = (CacheChitComponent)chooser.getFirstSelectedComponent();
				}
				
				// Trade with CACHE
				CharacterWrapper cacheCharacter = new CharacterWrapper(cache.getGameObject());
				CacheTransferDialog transferDialog = new CacheTransferDialog(
													gameHandler.getMainFrame(),
													character,
													cacheCharacter,
													gameHandler.getUpdateFrameListener());
				transferDialog.setVisible(true);
				
				// If cache is empty, delete it
				cache.testEmpty();
				RealmUtility.sortGameObjectsHold(cache.getGameObject(),false);
				
				QuestRequirementParams params = new QuestRequirementParams();
				params.actionType = CharacterActionType.Cache;
				if (character.testQuestRequirements(gameHandler.getMainFrame(), params)) {
					gameHandler.updateGlobalChat();
				}
			}
			else {
				completed = false;
			}
		}
		else {
			result = "Can only CACHE in a clearing!";
		}
	}

	/** Returns the chained action row spawned by this one (e.g. a table sub-roll or continuation),
	 *  or {@code null} if this row produced no follow-on action. */
	public ActionRow getNewAction() {
		return newAction;
	}

	/** Overrides the result string — used when external logic (e.g. a table) needs to
	 *  set the result directly rather than letting the action produce it. */
	public void setResult(String result) {
		this.result = result;
	}

	/** Returns {@code true} if this row was spawned as a side-effect of another action
	 *  (e.g. a curse from a search) rather than being a directly recorded action. */
	public boolean isSpawned() {
		return spawned;
	}

	/** Marks this row as spawned (a side-effect row, not a directly recorded action phase).
	 *  Spawned rows get an immediate {@code logAction()} call rather than waiting for turn-end. */
	public void setSpawned(boolean spawned) {
		this.spawned = spawned;
	}

	/** Replaces this action phase with a blank placeholder, recording {@code reason} for display.
	 *  Blank phases are skipped by dispatch but still advance the turn sequence. */
	public void makeBlankPhase(String reason) {
		blankReason = reason;
	}

	/** Returns {@code true} if this action phase has been replaced with a blank placeholder. */
	public boolean isBlankPhase() {
		return blankReason!=null;
	}

	/** Marks this action phase as invalid — it was recorded but can no longer legally execute.
	 *  Invalid phases are skipped by dispatch but still advance the turn sequence. */
	public void makeInvalidPhase() {
		invalid = true;
	}

	/** Returns {@code true} if this action phase has been marked invalid. */
	public boolean isInvalidPhase() {
		return invalid;
	}

	/** Marks this action as invalid in the planning phase (before daylight begins),
	 *  so the turn panel can warn the player before they try to execute it. */
	public void setInvalidPlannedPhase() {
		invalidPlanned = true;
	}

	/** Returns {@code true} if this action was flagged as invalid during planning. */
	public boolean isInvalidPlannedPhase() {
		return invalidPlanned;
	}

	/** Returns {@code true} if this is a Move action targeting an unlit cave clearing.
	 *  Used to warn the player that moving there will leave them in darkness. */
	public boolean willMoveToDarkCave() {
		return action.startsWith("M") && location.isInClearing() && location.clearing.isCave() && !location.clearing.isLighted();
	}

	/** Returns {@code true} if this character is acting as a follower for this action phase.
	 *  Follower rows skip pre/post-phase gates and are processed under the guide's turn. */
	public boolean getIsFollowing() {
		return isFollowing;
	}

	/** Sets the pony-lock flag, preventing this move from using pony movement rules
	 *  even if the character has a pony available. */
	public void setPonyLock(boolean ponyLock) {
		this.ponyLock = ponyLock;
	}

	/** Returns {@code true} if pony movement is suppressed for this action phase. */
	public boolean isPonyLock() {
		return ponyLock;
	}

	/** Returns {@code true} if this action phase is a Follow action.
	 *  Follow actions mark the character as a follower and are immediately completed. */
	public boolean isFollow() {
		ActionId id = CharacterWrapper.getIdForAction(action);
		return (id==ActionId.Follow);
	}
	
	public static void main(String[] args) {
		RealmLoader loader = new RealmLoader();
		CardComponent em = (CardComponent)RealmComponent.getRealmComponent(loader.getData().getGameObjectByName("Enchanted Meadow"));
		ChitComponent tr = (ChitComponent)RealmComponent.getRealmComponent(loader.getData().getGameObjectByName("Guard 1"));
		em.setFaceUp();
		ButtonOptionDialog chooser = new ButtonOptionDialog(new JFrame(),null,"Foobar!","Hey there!");
		chooser.addSelectionObject("Test");
		IconGroup group = new IconGroup(IconGroup.HORIZONTAL,2);
		group.addIcon(em.getMediumIcon());
		group.addIcon(tr.getMediumIcon());
		chooser.setSelectionObjectIcon("Test",group);
		chooser.setVisible(true);
		System.exit(0);
	}
}