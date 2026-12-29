package com.skyblockexp.teamsapi.extension.towny;

import com.skyblockexp.teamsapi.api.TeamsRelationService;
import com.skyblockexp.teamsapi.event.TeamRelationChangeEvent;
import com.skyblockexp.teamsapi.model.TeamRelation;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.bukkit.Bukkit;

/**
 * TeamsAPI {@link TeamsRelationService} backed by Towny town diplomacy data.
 *
 * <p>Support depends on available Towny runtime methods. When a relation method is
 * unavailable, this adapter degrades gracefully by returning {@code false} for
 * writes and {@link TeamRelation#NEUTRAL} for reads.</p>
 */
final class TownyRelationServiceAdapter implements TeamsRelationService {

    /** Towny API singleton object. */
    private final Object townyApi;

    /** Towny data source object. */
    private final Object dataSource;

    /** Town class. */
    private final Class<?> townClass;

    /**
     * Creates the Towny relation adapter.
     */
    TownyRelationServiceAdapter() {
        final Class<?> apiClass = TownyReflection.loadClass("com.palmergames.bukkit.towny.TownyAPI");
        this.townClass = TownyReflection.loadClass("com.palmergames.bukkit.towny.object.Town");
        this.townyApi = apiClass != null ? TownyReflection.invokeStatic(apiClass, "getInstance") : null;
        this.dataSource = townyApi != null ? TownyReflection.invoke(townyApi, "getDataSource") : null;
    }

    @Override
    public boolean setRelation(final UUID fromTeamId, final UUID toTeamId, final TeamRelation relation,
            final UUID initiatorUUID) {
        if (fromTeamId == null || toTeamId == null || relation == null || initiatorUUID == null) {
            return false;
        }
        final Object fromTown = getTownByUuid(fromTeamId);
        final Object toTown = getTownByUuid(toTeamId);
        if (fromTown == null || toTown == null) {
            return false;
        }
        final TeamRelation oldRelation = getRelation(fromTeamId, toTeamId);
        final TeamRelationChangeEvent event = new TeamRelationChangeEvent(
            new TownyTeamAdapter(fromTown),
            new TownyTeamAdapter(toTown),
            initiatorUUID,
            oldRelation,
            relation);
        Bukkit.getPluginManager().callEvent(event);
        if (event.isCancelled()) {
            return false;
        }
        final TeamRelation effective = event.getNewRelation();
        if (effective == TeamRelation.ALLY) {
            setSymmetricEnemy(fromTown, toTown, false);
            setSymmetricAlly(fromTown, toTown, true);
            return isAlly(fromTown, toTown);
        }
        if (effective == TeamRelation.ENEMY) {
            setSymmetricAlly(fromTown, toTown, false);
            setSymmetricEnemy(fromTown, toTown, true);
            return isEnemy(fromTown, toTown);
        }
        if (effective == TeamRelation.NEUTRAL || effective == TeamRelation.TRUCE) {
            return setNeutralBetween(fromTown, toTown);
        }
        return false;
    }

    @Override
    public TeamRelation getRelation(final UUID fromTeamId, final UUID toTeamId) {
        if (fromTeamId == null || toTeamId == null) {
            return TeamRelation.NEUTRAL;
        }
        if (fromTeamId.equals(toTeamId)) {
            return TeamRelation.MEMBER;
        }
        final Object fromTown = getTownByUuid(fromTeamId);
        final Object toTown = getTownByUuid(toTeamId);
        if (fromTown == null || toTown == null) {
            return TeamRelation.NEUTRAL;
        }
        if (isAlly(fromTown, toTown)) {
            return TeamRelation.ALLY;
        }
        if (isEnemy(fromTown, toTown)) {
            return TeamRelation.ENEMY;
        }
        return TeamRelation.NEUTRAL;
    }

    @Override
    public Map<UUID, TeamRelation> getRelations(final UUID teamId) {
        if (teamId == null) {
            return Collections.emptyMap();
        }
        final Object town = getTownByUuid(teamId);
        if (town == null) {
            return Collections.emptyMap();
        }

        final Map<UUID, TeamRelation> result = new LinkedHashMap<>();
        collectRelations(result, town, "getAllies", TeamRelation.ALLY);
        collectRelations(result, town, "getEnemies", TeamRelation.ENEMY);
        if (result.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(result);
    }

    @Override
    public boolean clearRelations(final UUID teamId) {
        final Map<UUID, TeamRelation> relations = getRelations(teamId);
        if (relations.isEmpty()) {
            return false;
        }
        final Object sourceTown = getTownByUuid(teamId);
        if (sourceTown == null) {
            return false;
        }
        boolean changed = false;
        for (final UUID targetTeamId : relations.keySet()) {
            final Object targetTown = getTownByUuid(targetTeamId);
            if (targetTown != null && setNeutralBetween(sourceTown, targetTown)) {
                changed = true;
            }
        }
        return changed;
    }

    /**
     * Collects ally/enemy relations from a Towny relation collection method.
     *
     * @param target relation map to populate
     * @param town source town
     * @param method relation collection method
     * @param relation mapped TeamsAPI relation
     */
    private static void collectRelations(final Map<UUID, TeamRelation> target, final Object town,
            final String method, final TeamRelation relation) {
        final Object value = TownyReflection.invoke(town, method);
        if (!(value instanceof Collection<?>)) {
            return;
        }
        for (final Object relationTown : (Collection<?>) value) {
            final UUID relationTownId = townUuid(relationTown);
            if (relationTownId != null) {
                target.put(relationTownId, relation);
            }
        }
    }

    /**
     * Adds or removes an alliance in both directions.
     *
     * @param fromTown first town
     * @param toTown second town
     * @param enabled whether the relation should exist
     * @return true when the relation changed
     */
    private static boolean setSymmetricAlly(final Object fromTown, final Object toTown, final boolean enabled) {
        final String method = enabled ? "addAlly" : "removeAlly";
        final boolean first = writeRelation(fromTown, toTown, method, "hasAlly", enabled);
        final boolean second = writeRelation(toTown, fromTown, method, "hasAlly", enabled);
        return first || second;
    }

    /**
     * Adds or removes enmity in both directions.
     *
     * @param fromTown first town
     * @param toTown second town
     * @param enabled whether the relation should exist
     * @return true when the relation changed
     */
    private static boolean setSymmetricEnemy(final Object fromTown, final Object toTown, final boolean enabled) {
        final String method = enabled ? "addEnemy" : "removeEnemy";
        final boolean first = writeRelation(fromTown, toTown, method, "hasEnemy", enabled);
        final boolean second = writeRelation(toTown, fromTown, method, "hasEnemy", enabled);
        return first || second;
    }

    /**
     * Removes any alliance or enmity between two towns.
     *
     * @param fromTown first town
     * @param toTown second town
     * @return true when the relation changed
     */
    private static boolean setNeutralBetween(final Object fromTown, final Object toTown) {
        final boolean allyChanged = setSymmetricAlly(fromTown, toTown, false);
        final boolean enemyChanged = setSymmetricEnemy(fromTown, toTown, false);
        return allyChanged || enemyChanged;
    }

    /**
     * Writes one side of a relation and confirms it, since Towny's writers return nothing.
     *
     * @param source town to change
     * @param target other town
     * @param writer Towny method that changes the relation
     * @param reader Towny method that reads the relation
     * @param expected state wanted afterwards
     * @return true when the relation changed
     */
    private static boolean writeRelation(final Object source, final Object target, final String writer,
            final String reader, final boolean expected) {
        if (hasRelation(source, target, reader) == expected) {
            return false;
        }
        TownyReflection.invoke(source, writer, new Class<?>[] {target.getClass()}, new Object[] {target});
        TownyReflection.invoke(source, "save");
        return hasRelation(source, target, reader) == expected;
    }

    /**
     * Reads one side of a relation.
     *
     * @param source town to read
     * @param target other town
     * @param reader Towny method that reads the relation
     * @return true when the relation exists
     */
    private static boolean hasRelation(final Object source, final Object target, final String reader) {
        return Boolean.TRUE.equals(TownyReflection.invoke(source, reader,
            new Class<?>[] {target.getClass()}, new Object[] {target}));
    }

    /**
     * Returns whether the first town lists the second as an ally.
     *
     * @param fromTown first town
     * @param toTown second town
     * @return true when the relation exists
     */
    private static boolean isAlly(final Object fromTown, final Object toTown) {
        return hasRelation(fromTown, toTown, "hasAlly");
    }

    /**
     * Returns whether the first town lists the second as an enemy.
     *
     * @param fromTown first town
     * @param toTown second town
     * @return true when the relation exists
     */
    private static boolean isEnemy(final Object fromTown, final Object toTown) {
        return hasRelation(fromTown, toTown, "hasEnemy");
    }

    /**
     * Extracts town UUID from a Towny town object.
     *
     * @param town town object
     * @return UUID or null
     */
    private static UUID townUuid(final Object town) {
        if (town == null) {
            return null;
        }
        final Object uuid = TownyReflection.invoke(town, "getUUID");
        if (uuid instanceof UUID) {
            return (UUID) uuid;
        }
        final Object legacyUuid = TownyReflection.invoke(town, "getUuid");
        if (legacyUuid instanceof UUID) {
            return (UUID) legacyUuid;
        }
        return null;
    }

    /**
     * Resolves a Towny town by UUID.
     *
     * @param uuid team UUID
     * @return town or null
     */
    private Object getTownByUuid(final UUID uuid) {
        if (uuid == null) {
            return null;
        }
        if (townyApi != null) {
            final Object fromApi = TownyReflection.invoke(townyApi, "getTown", new Class<?>[] {UUID.class},
                new Object[] {uuid});
            if (fromApi != null) {
                return fromApi;
            }
        }
        if (dataSource != null) {
            final Object fromDataSource = TownyReflection.invoke(dataSource, "getTown", new Class<?>[] {UUID.class},
                new Object[] {uuid});
            if (fromDataSource != null) {
                return fromDataSource;
            }
        }
        final Object towns = dataSource != null ? TownyReflection.invoke(dataSource, "getTowns")
            : TownyReflection.invoke(townyApi, "getTowns");
        if (!(towns instanceof Collection<?>)) {
            return null;
        }
        for (final Object candidate : (Collection<?>) towns) {
            final UUID candidateId = townUuid(candidate);
            if (uuid.equals(candidateId)) {
                return candidate;
            }
        }
        return null;
    }
}
