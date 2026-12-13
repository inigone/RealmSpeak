package com.robin.magic_realm.components.store;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;

import javax.swing.ImageIcon;
import javax.swing.JFrame;

import com.robin.game.objects.GameData;
import com.robin.game.objects.GamePool;
import com.robin.game.objects.GameObject;
import com.robin.general.swing.ButtonOptionDialog;
import com.robin.general.swing.ImageCache;
import com.robin.magic_realm.components.CharacterActionChitComponent;
import com.robin.magic_realm.components.GateChitComponent;
import com.robin.magic_realm.components.GuildChitComponent;
import com.robin.magic_realm.components.RealmComponent;
import com.robin.magic_realm.components.swing.RealmComponentOptionChooser;
import com.robin.magic_realm.components.swing.RealmObjectChooser;
import com.robin.magic_realm.components.utility.*;
import com.robin.magic_realm.components.wrapper.*;

public class MagicGuild extends GuildStore {

	// Level 2+: cancel-spell service triggers at day-end (see doGuildDayEndService)
	// Level 3+: cancel-curse service triggers at day-end (see doGuildDayEndService)
	public static String JOIN_GUILD_TEXT = "You have fulfilled the join requirement for the Magic Guild. You are now a member of the Magic Guild.";
	public static String JOIN_GUILD_TITLE = "Joining Magic Guild";

	private ArrayList<GameObject> greatTreasures;

	public MagicGuild(GuildChitComponent guild, CharacterWrapper character) {
		super(guild, character);
	}
	protected void setupGuildSpecific() {
		boolean journeymanMage = character.isGuildMember(trader) && character.getCurrentGuildLevel()==3;
		if (!journeymanMage && character.hasCurse(Constants.ASHES)) {
			reasonStoreNotAvailable = "The "+getTraderName()+" does not like your ASHES curse!";
			return;
		}

		greatTreasures = new ArrayList<GameObject>();
		for (GameObject go:character.getInventory()) {
			if (go.hasThisAttribute("treasure") && go.hasThisAttribute("great")) {
				greatTreasures.add(go);
			}
		}
	}
	private boolean madePayment() {
		RealmObjectChooser chooser = new RealmObjectChooser("Choose two Great Treasures to give to the Magic Guild.",character.getGameData(),false);
		chooser.setValidCount(2);
		chooser.addObjectsToChoose(greatTreasures);
		chooser.setVisible(true);
		if (chooser.pressedOkay()) {
			ArrayList<GameObject> toGive = chooser.getChosenObjects();
			for(GameObject go:toGive) {
				TradeUtility.loseItem(character,go,trader.getGameObject(),false);
				go.removeThisAttribute("great");
			}
			trader.getGameObject().addAll(toGive);
			return true;
		}
		return false;
	}
	private String chooseMagicType(JFrame frame) {
		ButtonOptionDialog chooser = new ButtonOptionDialog(frame,trader.getIcon(),"Which type of MAGIC chit?",getTraderName()+" Reward",false);
		chooser.addSelectionObject("I");
		chooser.addSelectionObject("II");
		chooser.addSelectionObject("III");
		chooser.addSelectionObject("IV");
		chooser.addSelectionObject("V");
		chooser.addSelectionObject("VI");
		chooser.addSelectionObject("VII");
		chooser.addSelectionObject("VIII");
		chooser.setVisible(true);
		return (String)chooser.getSelectedObject();
	}
	private ImageIcon guildBadgeIcon(CharacterWrapper character) {
		int level = Math.max(1, Math.min(4, character.getCurrentGuildLevel()));
		return ImageCache.getIcon("badges/magic" + level);
	}
	private String cancelOneSpell(JFrame frame, CharacterWrapper character) {
		SpellMasterWrapper smw = SpellMasterWrapper.getSpellMaster(character.getGameData());
		ArrayList<SpellWrapper> allSpells = new ArrayList<>(smw.getAffectingSpells(character.getGameObject()));
		HashSet<String> seen = new HashSet<>();
		for (SpellWrapper s : allSpells) seen.add(s.getGameObject().getStringId());
		for (GameObject item : character.getInventory()) {
			for (SpellWrapper s : smw.getAffectingSpells(item)) {
				if (seen.add(s.getGameObject().getStringId())) allSpells.add(s);
			}
		}
		if (allSpells.isEmpty()) return null;
		LinkedHashMap<String, SpellWrapper> labelToSpell = new LinkedHashMap<>();
		for (SpellWrapper spell : allSpells) {
			String target = spell.getTargetsName();
			String label = spell.getName() + (target != null && !"None".equals(target) ? " (on " + target + ")" : "");
			// ensure uniqueness if two spells share name+target
			String key = label;
			int n = 2;
			while (labelToSpell.containsKey(key)) key = label + " (" + (n++) + ")";
			labelToSpell.put(key, spell);
		}
		ButtonOptionDialog chooser = new ButtonOptionDialog(frame, guildBadgeIcon(character),
				"Magic Guild (Level 2+): Cancel which spell? (optional)", getTraderName()+" Service", true);
		for (String label : labelToSpell.keySet()) {
			chooser.addSelectionObject(label, true);
		}
		chooser.setVisible(true);
		String selected = (String) chooser.getSelectedObject();
		if (selected != null) {
			SpellWrapper spell = labelToSpell.get(selected);
			spell.expireSpell();
			System.out.println("[GUILD_TEST:MG-SPELL-01] "+character.getGameObject().getName()+" cancelled spell "+spell.getName()+" via Magic Guild service");
			return "Magic Guild: cancelled "+spell.getName()+" spell.";
		}
		return null;
	}
	private String cancelOneCurse(JFrame frame, CharacterWrapper character) {
		ArrayList<String> curses = character.getAllCurses();
		if (curses.isEmpty()) return null;
		ButtonOptionDialog chooser = new ButtonOptionDialog(frame, guildBadgeIcon(character), "Magic Guild (Level 3+): Cancel which curse? (optional)", getTraderName()+" Service", true);
		for (String curse : curses) {
			chooser.addSelectionObject(curse, true);
		}
		chooser.setVisible(true);
		String selected = (String)chooser.getSelectedObject();
		if (selected != null) {
			character.removeCurse(selected);
			System.out.println("[GUILD_TEST:MG-CURSE-01] "+character.getGameObject().getName()+" cancelled curse "+selected+" via Magic Guild service");
			return "Magic Guild: removed "+selected+" curse.";
		}
		return null;
	}
	protected String doGuildService(JFrame frame, int level) {
		return null; // Services trigger at day-end (see doGuildDayEndService)
	}
	public String doGuildDayEndService(JFrame frame, CharacterWrapper character) {
		int level = character.getCurrentGuildLevel();
		if (level < 2) return null;
		String result = cancelOneSpell(frame, character);
		if (level >= 3) {
			String curseResult = cancelOneCurse(frame, character);
			if (result == null) result = curseResult;
			else if (curseResult != null) result = result + " " + curseResult;
		}
		return result;
	}

	// Level 1+: -1 Reading Runes Table DRM (permanent, max -1 — skip if character already has it)
	public void applyGuildBenefit1(JFrame frame, CharacterWrapper character) {
		if (!character.getGameObject().hasThisAttribute(Constants.GUILD_BENEFIT+"_1")) {
			if (!hasDiemod(character, "-1:ReadRunes:")) {
				// No -1 ReadRunes DRM exists yet — add it and take ownership
				character.getGameObject().addThisAttributeListItem(Constants.DIEMOD,"-1:ReadRunes:all");
				character.getGameObject().setThisAttribute(Constants.GUILD_BENEFIT_1_DIEMOD);
			} else if (character.getGameObject().hasThisAttribute(Constants.GUILD_TRAINING_DIEMOD)) {
				// Training's -1 is already present; transfer ownership to the permanent benefit
				// so the training expiry doesn't remove what is now a permanent DRM.
				character.getGameObject().removeThisAttribute(Constants.GUILD_TRAINING_DIEMOD);
				character.getGameObject().setThisAttribute(Constants.GUILD_BENEFIT_1_DIEMOD);
			}
			character.getGameObject().setThisAttribute(Constants.GUILD_BENEFIT+"_1");
			System.out.println("[GUILD_TEST:MG-BEN-01] "+character.getGameObject().getName()+" granted Level 1 Magic Guild benefit (-1 ReadRunes DRM)");
		}
	}
	public void unapplyGuildBenefit1(JFrame frame, CharacterWrapper character) {
		if (character.getGameObject().hasThisAttribute(Constants.GUILD_BENEFIT+"_1")) {
			if (character.getGameObject().hasThisAttribute(Constants.GUILD_BENEFIT_1_DIEMOD)) {
				character.getGameObject().removeThisAttributeListItem(Constants.DIEMOD,"-1:ReadRunes:all");
				character.getGameObject().removeThisAttribute(Constants.GUILD_BENEFIT_1_DIEMOD);
			}
			character.getGameObject().removeThisAttribute(Constants.GUILD_BENEFIT+"_1");
		}
	}

	// Level 2+: extra ENCHANT phase per turn + native relationship
	public void applyGuildBenefit2(JFrame frame, CharacterWrapper character) {
		if (!character.getGameObject().hasThisAttribute(Constants.GUILD_BENEFIT+"_2")) {
			GuildPhaseRegistry.applyBenefit(character, MAGIC_GUILD, 2);
			character.getGameObject().setThisAttribute(Constants.GUILD_BENEFIT+"_2");
			chooseFriendlinessGain(frame);
			System.out.println("[GUILD_TEST:MG-BEN-02] "+character.getGameObject().getName()+" granted Level 2 Magic Guild benefit (extra ENCHANT + native relationship)");
		}
	}
	public void unapplyGuildBenefit2(JFrame frame, CharacterWrapper character) {
		if (character.getGameObject().hasThisAttribute(Constants.GUILD_BENEFIT+"_2")) {
			GuildPhaseRegistry.unapplyBenefit(character, MAGIC_GUILD, 2);
			character.getGameObject().removeThisAttribute(Constants.GUILD_BENEFIT+"_2");
		}
	}

	// Level 3+: unspent alerted magic chits do not fatigue + native relationship
	public void applyGuildBenefit3(JFrame frame, CharacterWrapper character) {
		if (!character.getGameObject().hasThisAttribute(Constants.GUILD_BENEFIT+"_3")) {
			character.getGameObject().setThisAttribute(Constants.NO_MAGIC_FATIGUE);
			character.getGameObject().setThisAttribute(Constants.GUILD_BENEFIT+"_3");
			chooseFriendlinessGain(frame);
			System.out.println("[GUILD_TEST:MG-BEN-03] "+character.getGameObject().getName()+" granted Level 3 Magic Guild benefit (no magic fatigue + native relationship)");
		}
	}
	public void unapplyGuildBenefit3(JFrame frame, CharacterWrapper character) {
		if (character.getGameObject().hasThisAttribute(Constants.GUILD_BENEFIT+"_3")) {
			character.getGameObject().removeThisAttribute(Constants.NO_MAGIC_FATIGUE);
			character.getGameObject().removeThisAttribute(Constants.GUILD_BENEFIT+"_3");
		}
	}

	// Level 4 (Master, unique): change one MAGIC chit to any other type + native relationship
	public void applyGuildBenefit4(JFrame frame, CharacterWrapper character) {
		if (character.getGameObject().hasThisAttribute(Constants.GUILD_BENEFIT+"_4")) return;
		for (GameObject livingCharacter : RealmUtility.getLivingCharacters(character.getGameData())) {
			CharacterWrapper lc = new CharacterWrapper(livingCharacter);
			if (MAGIC_GUILD.equals(lc.getCurrentGuild(false))) {
				if (livingCharacter.getId()!=character.getGameObject().getId() &&
						(livingCharacter.hasThisAttribute(Constants.GUILD_BENEFIT+"_4") ||
						 livingCharacter.hasThisAttribute(Constants.GUILD_BENEFIT_SUCESSOR))) {
					return;
				}
			}
		}
		// Collect MAGIC chits the character can choose from
		ArrayList<CharacterActionChitComponent> magicChits = new ArrayList<>();
		for (CharacterActionChitComponent chit : character.getAllChits()) {
			if ("magic".equals(chit.getGameObject().getThisAttribute("action"))) {
				magicChits.add(chit);
			}
		}
		if (magicChits.isEmpty()) return;
		RealmComponentOptionChooser chooser = new RealmComponentOptionChooser(frame,
				"Magic Guild Master: Choose a MAGIC chit to change type:",false);
		for (CharacterActionChitComponent chit : magicChits) {
			chooser.addGameObject(chit.getGameObject(), chit.getGameObject().getName());
		}
		chooser.setVisible(true);
		if (chooser.getSelectedText()==null) return;
		String newType = chooseMagicType(frame);
		if (newType==null) return;
		GameObject chosen = chooser.getFirstSelectedComponent().getGameObject();
		chosen.setThisAttribute("magic", newType);
		character.getGameObject().setThisAttribute(Constants.GUILD_BENEFIT+"_4");
		chooseFriendlinessGain(frame);
		RealmLogging.logMessage(character.getGameObject().getName(),"Magic Guild Master: changed "+chosen.getName()+" to "+newType+" type.");
		System.out.println("[GUILD_TEST:MG-BEN-04] "+character.getGameObject().getName()+" granted Level 4 Magic Guild benefit (MAGIC chit changed to type "+newType+")");
	}
	public void unapplyGuildBenefit4(JFrame frame, CharacterWrapper character) {
		// Chit modification is permanent; just clear the flag
		character.getGameObject().removeThisAttribute(Constants.GUILD_BENEFIT+"_4");
	}

	// Training bonus: -1 ReadRunes DRM for pledge holders (Level 0) only, max -1 — skip if already present
	public void applyGuildTrainingBonus(JFrame frame, CharacterWrapper character) {
		if (!character.getGameObject().hasThisAttribute(Constants.MAGIC_GUILD_TRAINING)) {
			if (character.getCurrentGuildLevel() == 0 && !hasDiemod(character, "-1:ReadRunes:")) {
				character.getGameObject().addThisAttributeListItem(Constants.DIEMOD,"-1:ReadRunes:all");
				character.getGameObject().setThisAttribute(Constants.GUILD_TRAINING_DIEMOD);
				System.out.println("[GUILD_TEST:MG-TRAIN-ON] "+character.getGameObject().getName()+" received Magic Guild training bonus (-1 ReadRunes for 14 days)");
			}
			character.getGameObject().setThisAttribute(Constants.MAGIC_GUILD_TRAINING);
		}
	}
	public void unapplyGuildTrainingBonus(JFrame frame, CharacterWrapper character) {
		if (character.getGameObject().hasThisAttribute(Constants.MAGIC_GUILD_TRAINING)) {
			if (character.getGameObject().hasThisAttribute(Constants.GUILD_TRAINING_DIEMOD)) {
				character.getGameObject().removeThisAttributeListItem(Constants.DIEMOD,"-1:ReadRunes:all");
				character.getGameObject().removeThisAttribute(Constants.GUILD_TRAINING_DIEMOD);
			}
			character.getGameObject().removeThisAttribute(Constants.MAGIC_GUILD_TRAINING);
			System.out.println("[GUILD_TEST:MG-TRAIN-OFF] "+character.getGameObject().getName()+" Magic Guild training bonus expired");
		}
	}
	@Override
	public ArrayList<String[]> getAvailableTrainings(CharacterWrapper character) {
		ArrayList<String[]> options = new ArrayList<>();
		if (character.getCurrentGuildLevel() == 0 && !character.getGameObject().hasThisAttribute(Constants.MAGIC_GUILD_TRAINING)) {
			options.add(new String[]{Constants.GUILD_TRAINING_PLEDGE, "Pledge Training: Read Runes −1 DRM, 2 weeks"});
		}
		if (character.getCurrentGuildLevel() >= 4
				&& !character.getGameObject().hasThisAttribute(Constants.GUILD_NAMED_GATE_LEARNED)
				&& hasUndiscoveredGates(character)) {
			options.add(new String[]{Constants.GUILD_TRAINING_NAMED_GATE, "L4 Service: Discover a named gate of your choice (once only)"});
		}
		return options;
	}

	public String applyServiceTraining(JFrame frame, CharacterWrapper character, String trainingKey) {
		if (Constants.GUILD_TRAINING_NAMED_GATE.equals(trainingKey)) {
			ArrayList<GateChitComponent> undiscovered = getUndiscoveredGates(character);
			if (undiscovered.isEmpty()) return null;
			ButtonOptionDialog chooser = new ButtonOptionDialog(frame, guildBadgeIcon(character),
					"Magic Guild Master: Choose a named gate to discover:", getTraderName()+" Service", true);
			for (GateChitComponent gate : undiscovered) {
				chooser.addSelectionObject(gate.getGameObject().getName(), true);
			}
			chooser.setVisible(true);
			String selected = (String) chooser.getSelectedObject();
			if (selected != null) {
				character.addOtherChitDiscovery(selected);
				character.getGameObject().setThisAttribute(Constants.GUILD_NAMED_GATE_LEARNED, selected);
				System.out.println("[GUILD_TEST:MG-GATE-01] "+character.getGameObject().getName()+" discovered gate "+selected+" via Magic Guild L4 service");
				return "Magic Guild: discovered the location of "+selected+".";
			}
		}
		return null;
	}

	private boolean hasUndiscoveredGates(CharacterWrapper character) {
		return !getUndiscoveredGates(character).isEmpty();
	}

	private ArrayList<GateChitComponent> getUndiscoveredGates(CharacterWrapper character) {
		ArrayList<GateChitComponent> result = new ArrayList<>();
		GameData data = character.getGameObject().getGameData();
		GamePool pool = new GamePool(data.getGameObjects());
		for (GameObject go : pool.find(RealmComponent.GATE)) {
			RealmComponent rc = RealmComponent.getRealmComponent(go);
			if (rc != null && rc.isGate() && !character.hasOtherChitDiscovery(go.getName())) {
				result.add((GateChitComponent) rc);
			}
		}
		return result;
	}

	public boolean validateRequirementAndJoin(JFrame frame, CharacterWrapper character, GameObject spell) {
		if (character.hasGuildJoinRequirement()) {
			character.setGuildJoinRequirement(false);
			character.setCurrentGuildLevel(1);
			applyGuildBenefit(frame, character, 1);
			System.out.println("[GUILD_TEST:MG-JOIN-01] "+character.getGameObject().getName()+" joined Magic Guild");
			return true;
		}
		return false;
	}
}
