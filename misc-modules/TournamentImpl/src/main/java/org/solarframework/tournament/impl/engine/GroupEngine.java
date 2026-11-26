package org.solarframework.tournament.impl.engine;

import org.solarframework.tournament.api.BracketSide;
import org.solarframework.tournament.api.PhaseType;
import org.solarframework.tournament.api.SeedingMethod;
import org.solarframework.tournament.api.TournamentException;
import org.solarframework.tournament.util.StandingsCalculator;
import org.solarframework.tournament.obj.Standing;
import org.solarframework.tournament.util.Seeder;
import org.solarframework.tournament.obj.Match;
import org.solarframework.tournament.obj.Participant;
import org.solarframework.tournament.obj.Phase;
import org.solarframework.tournament.obj.Standing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Round robin, optionally split into several groups. Fixtures come from the circle method: fix the
 * first entrant, rotate the rest, and every round is a valid full pairing. An odd group gets a
 * rotating bye.
 *
 * <p>Serves {@link PhaseType#ROUND_ROBIN} (a single group) and {@link PhaseType#GROUP} (many).
 */
public class GroupEngine extends AbstractPhaseEngine {

    private final PhaseType type;

    public GroupEngine(PhaseType type) { this.type = type; }
    public GroupEngine() { this(PhaseType.GROUP); }

    @Override
    public PhaseType type() { return type; }

    @Override
    public void generate(Phase phase, List<Participant> entrants) {
        if (entrants.size() < 2) throw TournamentException.of("A group phase needs at least 2 entrants, got %d", entrants.size());
        int groups = type == PhaseType.ROUND_ROBIN ? 1 : resolveGroupCount(phase, entrants.size());
        phase.setGroupCount(groups);
        phase.setParticipantCount(entrants.size());
        boolean snake = phase.getSeedingMethod() != SeedingMethod.ORDER;
        List<List<Participant>> split = Seeder.intoGroups(entrants, groups, snake);

        int maxRounds = 0;
        for (int g = 0; g < split.size(); g++) {
            List<Participant> members = split.get(g);
            for (int i = 0; i < members.size(); i++) phase.getStandings().add(new Standing(phase, members.get(i).getID(), g, i + 1));
            maxRounds = Math.max(maxRounds, scheduleGroup(phase, g, members));
        }
        phase.setTotalRounds(maxRounds);
        phase.setCurrentRound(1);
        numberMatches(phase);
        resolveByes(phase);
        StandingsCalculator.recompute(phase);
        log.info("Generated {} phase '{}': {} entrants across {} group(s), {} rounds, {} matches",
                type, phase.getName(), entrants.size(), groups, maxRounds, phase.getMatches().size());
    }

    /** Explicit group count wins; otherwise derive it from the requested group size. */
    private int resolveGroupCount(Phase phase, int entrants) {
        if (phase.getGroupCount() > 1) return Math.min(phase.getGroupCount(), entrants);
        if (phase.getGroupSize() > 1) return Math.max(1, (int) Math.ceil((double) entrants / phase.getGroupSize()));
        return 1;
    }

    /**
     * Circle method. With an odd field a null placeholder is added; whoever is drawn against it
     * sits that round out, which spreads the bye evenly.
     * @return number of rounds scheduled
     */
    private int scheduleGroup(Phase phase, int groupIndex, List<Participant> members) {
        List<Participant> arr = new ArrayList<>(members);
        if (arr.size() % 2 == 1) arr.add(null);
        int n = arr.size(), rounds = n - 1, half = n / 2;
        int legs = phase.isDoubleRoundRobin() ? 2 : 1;
        int position = 0;
        for (int leg = 0; leg < legs; leg++) {
            List<Participant> rot = new ArrayList<>(arr);
            for (int r = 0; r < rounds; r++) {
                for (int i = 0; i < half; i++) {
                    Participant a = rot.get(i), b = rot.get(n - 1 - i);
                    if (a == null || b == null) continue;
                    Match m = newMatch(phase, BracketSide.GROUP, leg * rounds + r + 1, position++);
                    m.setGroupIndex(groupIndex);
                    // Second leg swaps sides so home/away is balanced.
                    m.setParticipantID1(leg == 0 ? a.getID() : b.getID());
                    m.setParticipantID2(leg == 0 ? b.getID() : a.getID());
                }
                rot.add(1, rot.removeLast());
            }
        }
        return rounds * legs;
    }

    @Override
    public List<Match> onMatchDecided(Phase phase, Match match) {
        StandingsCalculator.recompute(phase);
        phase.setCurrentRound(phase.getPendingMatches().stream().mapToInt(Match::getRound).min().orElse(phase.getTotalRounds()));
        return List.of();
    }

    /**
     * Qualifiers are taken group-position by group-position: every group winner first, then every
     * runner-up, and so on, which is what seeds a playoff bracket sensibly.
     */
    @Override
    public List<Participant> getQualifiers(Phase phase) {
        List<Standing> ranked = rank(phase);
        int perGroup = phase.getAdvancePerGroup();
        int total = phase.getEffectiveAdvanceTotal();
        List<Standing> picked = new ArrayList<>();
        for (int i = 1; i <= Math.max(1, perGroup); i++) {
            int pos = i;
            picked.addAll(ranked.stream().filter(s -> s.getRank() == pos).sorted(orderAcrossGroups()).toList());
        }
        List<Standing> qualified = picked.size() > total ? picked.subList(0, total) : picked;
        for (Standing s : ranked) { s.setQualified(qualified.contains(s)); s.setEliminated(!qualified.contains(s)); }
        return qualified.stream().map(Standing::getParticipant).flatMap(Optional::stream).toList();
    }

    /** Compares equally placed entrants from different groups - best record goes through highest. */
    private Comparator<Standing> orderAcrossGroups() {
        return Comparator.comparingDouble(Standing::getPoints).reversed()
                .thenComparing(Comparator.comparingInt(Standing::getGameDiff).reversed())
                .thenComparing(Comparator.comparingInt(Standing::getScoreDiff).reversed())
                .thenComparingInt(Standing::getGroupIndex);
    }
}
