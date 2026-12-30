package net.kroia.stockmarket.minecraft.command;

import net.kroia.modutilities.PermissionCompat;
import net.kroia.modutilities.discord.DiscordWebhooks;
import net.kroia.modutilities.networking.client_server.arrs.RequestNotSentException;
import com.google.gson.JsonObject;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import net.kroia.banksystem.util.ItemID;
import net.kroia.stockmarket.api.command.IAsyncStockMarketCommandHandler;
import net.kroia.stockmarket.api.command.IServerStockMarketCommandHandler;
import net.kroia.stockmarket.StockMarketMod;
import net.kroia.stockmarket.StockMarketModBackend;
import net.kroia.stockmarket.api.pluginmanager.IServerPluginManager;
import net.kroia.stockmarket.data.DataManager;
import net.kroia.stockmarket.data.DatabaseManager;
import net.kroia.stockmarket.networking.packet.OpenUIPacket;
import net.kroia.stockmarket.networking.request.NewsAdminRequest;
import net.kroia.stockmarket.pluginsystem.plugin.ServerPlugin;
import net.kroia.stockmarket.pluginsystem.pluginmanager.ServerPluginManager;
import net.kroia.stockmarket.pluginsystem.plugins.NewsPlugin;
import net.kroia.stockmarket.util.MultiServerUtils;
import net.kroia.stockmarket.util.SlaveTrustCache;
import net.kroia.stockmarket.util.StockMarketPermissions;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPreset;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetCategory;
import net.kroia.stockmarket.stockmarket.market.preset.MarketPresetManager;
import net.minecraft.commands.CommandBuildContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.Consumer;
import java.util.stream.Collectors;


public class StockMarketCommands {
    private static StockMarketModBackend.ServerInstances BACKEND_INSTANCES;
    public static void setBackend(StockMarketModBackend.ServerInstances backend) {
        StockMarketCommands.BACKEND_INSTANCES = backend;
    }

    private static IAsyncStockMarketCommandHandler handler() {
        return BACKEND_INSTANCES.COMMAND_HANDLER.getAsync();
    }
    private static IServerStockMarketCommandHandler masterHandler() {
        return BACKEND_INSTANCES.COMMAND_HANDLER.getSync();
    }
    private static boolean isMaster() {
        return BACKEND_INSTANCES.COMMAND_HANDLER.getSync() != null;
    }

    /**
     * T-192: {@code /stockmarket alerts on|off}. Stores the executor's alert chat toggle on the master;
     * alerts are still logged (and posted to Discord) while it is off.
     *
     * @param source  the command source (must be a player)
     * @param enabled true = chat alerts on
     * @return the command result
     */
    private static int setAlerts(CommandSourceStack source, boolean enabled) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        if (!isMaster())
            source.sendFailure(Component.translatable("message.stockmarket.command_master_only"));
        else if (net.kroia.stockmarket.util.TradeAlerts.setAlertsEnabled(player.getUUID(), enabled))
            player.sendSystemMessage(Component.translatable(enabled ? "message.stockmarket.alerts.on" : "message.stockmarket.alerts.off"));
        else
            source.sendFailure(Component.translatable("message.stockmarket.alerts.failed"));
        return Command.SINGLE_SUCCESS;
    }

    // Method to register commands
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher, CommandBuildContext commandBuildContext, Commands.CommandSelection commandSelection) {


        // /StockMarket setPriceCandleTimeInterval <seconds>                            - Set the interval for the price candles. (Each candle will represent this amount of time)
        // /StockMarket createDefaultBots                                               - Create default bots
        // /StockMarket createDefaultBot <itemID>                                       - Create a default bot for that item if presets are available
        // /StockMarket order cancelAll                                                 - Cancel all order
        // /StockMarket order cancelAll <itemID>                                        - Cancel all order of an item
        // /StockMarket order <username> cancelAll                                      - Cancel all order of a player
        // /StockMarket order <username> cancelAll <itemID>                             - Cancel all order of a player for an item
        // /StockMarket BotSettingsGUI                                                  - Open the settings GUI for the stockmarket bots
        // /StockMarket ManagementGUI                                                   - Open the management GUI to create and remove trading items
        // /StockMarket <itemID> bot settings get                                       - Get bot settings
        // /StockMarket <itemID> bot settings set enabled                               - Enable bot
        // /StockMarket <itemID> bot settings set disabled                              - Disable bot
        // /StockMarket <itemID> bot settings set volatility <volatility>               - Set volatility
        // /StockMarket <itemID> bot settings set orderRandomness <randomness>          - Set scale for random stockmarket order
        // /StockMarket <itemID> bot settings set targetPriceRange <priceRange>         - Set imbalance price range
        // /StockMarket <itemID> bot settings set targetItemBalance <balance>           - Set target item balance
        // /StockMarket <itemID> bot settings set maxOrderCount <orderCount>            - Set max order count
        // /StockMarket <itemID> bot settings set volumeScale <volumeScale>             - Set volume scale
        // /StockMarket <itemID> bot settings set volumeSpread <volumeSpread>           - Set volume spread
        // /StockMarket <itemID> bot settings set volumeRandomness <volumeRandomness>   - Set volume randomness
        // /StockMarket <itemID> bot settings set timer <timer>                         - Set timer
        // /StockMarket <itemID> bot settings set minTimer <timer>                      - Set min timer
        // /StockMarket <itemID> bot settings set maxTimer <timer>                      - Set max timer
        // /StockMarket <itemID> bot settings set pidP <pidP>                           - Set PID P
        // /StockMarket <itemID> bot settings set pidI <pidI>                           - Set PID I
        // /StockMarket <itemID> bot settings set pidD <pidD>                           - Set PID D
        // /StockMarket <itemID> bot settings set pidIntegratedError <pidIntegratedError> - Set the current integrated error of the PID controller
        // /StockMarket <itemID> bot create                                             - Create bot
        // /StockMarket <itemID> bot remove                                             - Remove bot
        // /StockMarket <itemID> create                                                 - Create marketplace
        // /StockMarket <itemID> remove                                                 - Remove marketplace
        // /StockMarket <itemID> open                                                   - Open the marketplace for trading
        // /StockMarket <itemID> close                                                  - Close the marketplace for trading
        // /StockMarket <itemID> currentPrice                                           - Get current price
        // /StockMarket save                                                            - Save stockmarket data
        // /StockMarket load                                                            - Load stockmarket data


        dispatcher.register(Commands.literal("stockmarket")
                .then(Commands.literal("op")
                        .requires(source -> PermissionCompat.hasPermission(source, StockMarketPermissions.COMMAND_OP, StockMarketPermissions.FALLBACK_LEVEL)) // Admin-only
                        .executes(context -> {
                            CommandSourceStack source = context.getSource();
                            ServerPlayer player = source.getPlayerOrException();
                            if (isMaster())
                                masterHandler().stockmarket_setStockmarketAdminMode(player.getUUID(), true);
                            else
                                source.sendFailure(Component.translatable("message.stockmarket.command_master_only"));
                            return Command.SINGLE_SUCCESS;
                        })
                        .then(Commands.argument("username", StringArgumentType.string()).suggests((context, builder) -> getPlayerNamesSuggestion(builder))
                                .executes(context -> {
                                    CommandSourceStack source = context.getSource();
                                    ServerPlayer player = source.getPlayerOrException();
                                    String toPlayer = StringArgumentType.getString(context, "username");
                                    if (isMaster())
                                        masterHandler().stockmarket_setStockmarketAdminMode_user(player.getUUID(), toPlayer, true);
                                    else
                                        source.sendFailure(Component.translatable("message.stockmarket.command_master_only"));
                                    return Command.SINGLE_SUCCESS;
                                })
                        )
                )
                .then(Commands.literal("deop")
                        .requires(source -> PermissionCompat.hasPermission(source, StockMarketPermissions.COMMAND_OP, StockMarketPermissions.FALLBACK_LEVEL)) // Admin-only
                        .executes(context -> {
                            CommandSourceStack source = context.getSource();
                            ServerPlayer player = source.getPlayerOrException();
                            if (isMaster())
                                masterHandler().stockmarket_setStockmarketAdminMode(player.getUUID(), false);
                            else
                                source.sendFailure(Component.translatable("message.stockmarket.command_master_only"));
                            return Command.SINGLE_SUCCESS;
                        })
                        .then(Commands.argument("username", StringArgumentType.string()).suggests((context, builder) -> getPlayerNamesSuggestion(builder))
                                .executes(context -> {
                                    CommandSourceStack source = context.getSource();
                                    ServerPlayer player = source.getPlayerOrException();
                                    String toPlayer = StringArgumentType.getString(context, "username");
                                    if (isMaster())
                                        masterHandler().stockmarket_setStockmarketAdminMode_user(player.getUUID(), toPlayer, false);
                                    else
                                        source.sendFailure(Component.translatable("message.stockmarket.command_master_only"));
                                    return Command.SINGLE_SUCCESS;
                                })
                        )
                )
                // T-192: /stockmarket alerts on|off - the executor's own alert chat toggle (persisted, master only).
                // Same node as receiving alerts: whoever gets them may switch them off.
                .then(Commands.literal("alerts")
                        .requires(source -> PermissionCompat.hasPermission(source, StockMarketPermissions.NOTIFY, StockMarketPermissions.FALLBACK_LEVEL))
                        .then(Commands.literal("on").executes(context -> setAlerts(context.getSource(), true)))
                        .then(Commands.literal("off").executes(context -> setAlerts(context.getSource(), false)))
                )
                .then(Commands.literal("manage")
                        .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_MANAGE)) // SM-266: admin flag checked in runAsAdmin
                        .executes(context -> {
                            CommandSourceStack source = context.getSource();
                            ServerPlayer player = source.getPlayerOrException();
                            runAsAdmin(source, () -> OpenUIPacket.sendToClient(player, OpenUIPacket.GUIType.MANAGEMENT));
                            return Command.SINGLE_SUCCESS;
                        })

                )
                .then(Commands.literal("devTestScreen")
                        .requires(source -> StockMarketMod.ENABLE_DEV_FEATURES && PermissionCompat.hasPermission(source, StockMarketPermissions.COMMAND_DEVTEST, StockMarketPermissions.FALLBACK_LEVEL))
                        .executes(context -> {
                            CommandSourceStack source = context.getSource();
                            ServerPlayer player = source.getPlayerOrException();
                            handler().stockmarket_devTestScreen_async(player.getUUID());
                            return Command.SINGLE_SUCCESS;
                        })

                )
                // Dev-only: export recipe images to PNG files
                .then(Commands.literal("exportrecipes")
                        .requires(source -> StockMarketMod.ENABLE_DEV_FEATURES && PermissionCompat.hasPermission(source, StockMarketPermissions.COMMAND_EXPORTRECIPES, StockMarketPermissions.FALLBACK_LEVEL))
                        .executes(context -> {
                            CommandSourceStack source = context.getSource();
                            ServerPlayer player = source.getPlayerOrException();
                            OpenUIPacket.sendToClient(player, OpenUIPacket.GUIType.EXPORT_RECIPES);
                            return Command.SINGLE_SUCCESS;
                        })
                )
                // /stockmarket preset add <category> [name]
                // Captures the executing player's MAIN-HAND ItemStack as a new market preset.
                // Unlike the PresetEditorTab item picker (which builds stacks from the item
                // registry), this captures component-bearing survival items too: renamed items,
                // TFC food, enchanted gear, etc. The optional [name] sets a custom name on the
                // captured stack, which is how a preset's display name is represented; without
                // it the preset keeps the item's normal hover name.
                .then(Commands.literal("preset")
                        .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_PRESET)) // SM-266: admin flag checked in runAsAdmin
                        .then(Commands.literal("add")
                                .then(Commands.argument("category", StringArgumentType.string())
                                        .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getPresetCategoryNamesSuggestion(builder)))
                                        .executes(context -> {
                                            String category = StringArgumentType.getString(context, "category");
                                            runAsAdmin(context.getSource(), () -> addHeldItemPreset(context.getSource(), category, null));
                                            return Command.SINGLE_SUCCESS;
                                        })
                                        .then(Commands.argument("name", StringArgumentType.string())
                                                .executes(context -> {
                                                    String category = StringArgumentType.getString(context, "category");
                                                    String name = StringArgumentType.getString(context, "name");
                                                    runAsAdmin(context.getSource(), () -> addHeldItemPreset(context.getSource(), category, name));
                                                    return Command.SINGLE_SUCCESS;
                                                })
                                        )
                                )
                        )
                )
                // /stockmarket news                              - open the newspaper screen (player-level)
                // /stockmarket news reload                       - reload the JSON event definitions (admin)
                // /stockmarket news trigger <eventId> [market]   - fire an event now, bypassing cooldown/weights (admin)
                // /stockmarket news list                         - loaded definitions + active events + cooldowns (admin)
                // /stockmarket news stop <eventId|all>           - hard-stop active event(s): influence removed in any phase, full cooldown restarts (admin, T-093 semantics)
                // /stockmarket news skipphase <eventId>          - fast-forward an active event to the start of its next phase (admin, T-093)
                // /stockmarket news info <eventId>               - full event details: texts, impact, matched markets (admin)
                // /stockmarket news enable <eventId>             - re-enable a disabled event (admin, T-081)
                // /stockmarket news disable <eventId>            - disable an event; it can never activate while disabled (admin, T-081)
                // /stockmarket news resetcooldown <eventId>      - clear an event's remaining cooldown (admin, T-085)
                // /stockmarket news scheduler show               - effective scheduler values + upcoming timeline (admin, T-082)
                // /stockmarket news scheduler set <key> <value>  - override one scheduler value (admin, T-082)
                // /stockmarket news scheduler reset [key]        - reset one/all overrides to the file values (admin, T-082)
                // /stockmarket news registry list                - world-event registry: fire records + custom key/values (admin, T-099)
                // /stockmarket news registry clear all           - wipe the whole registry (admin, T-099)
                // /stockmarket news registry clear <eventId>     - delete one event's fire record ("never fired" again) (admin, T-099)
                // /stockmarket news registry clear key <key>     - delete one custom key/value pair (admin, T-099)
                // All admin ops go through the single NewsAdminRequest (auto master-routing),
                // so they work identically on master and slave servers (T-076).
                .then(Commands.literal("news")
                        // No-args: player-level, NOT admin — opens the newspaper client-side
                        // via OpenUIPacket (commands run server-side, same pattern as
                        // /stockmarket exportrecipes and the management GUI open).
                        .executes(context -> {
                            ServerPlayer player = context.getSource().getPlayerOrException();
                            OpenUIPacket.sendToClient(player, OpenUIPacket.GUIType.NEWS);
                            return Command.SINGLE_SUCCESS;
                        })
                        .then(Commands.literal("reload")
                                .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_NEWS)) // SM-266: admin flag checked in runAsAdmin
                                .executes(context -> {
                                    executeNewsAdminOp(context.getSource(),
                                            NewsAdminRequest.Op.RELOAD, null, null);
                                    return Command.SINGLE_SUCCESS;
                                })
                        )
                        .then(Commands.literal("trigger")
                                .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_NEWS)) // SM-266: admin flag checked in runAsAdmin
                                .then(Commands.argument("eventId", StringArgumentType.string())
                                        .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getNewsEventIdsSuggestion(builder)))
                                        .executes(context -> {
                                            executeNewsAdminOp(context.getSource(), NewsAdminRequest.Op.TRIGGER,
                                                    StringArgumentType.getString(context, "eventId"), null);
                                            return Command.SINGLE_SUCCESS;
                                        })
                                        .then(Commands.argument("market", StringArgumentType.string())
                                                .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getMarketNamesSuggestion(builder)))
                                                .executes(context -> {
                                                    executeNewsAdminOp(context.getSource(), NewsAdminRequest.Op.TRIGGER,
                                                            StringArgumentType.getString(context, "eventId"),
                                                            StringArgumentType.getString(context, "market"));
                                                    return Command.SINGLE_SUCCESS;
                                                })
                                        )
                                )
                        )
                        .then(Commands.literal("list")
                                .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_NEWS)) // SM-266: admin flag checked in runAsAdmin
                                .executes(context -> {
                                    executeNewsAdminOp(context.getSource(),
                                            NewsAdminRequest.Op.LIST, null, null);
                                    return Command.SINGLE_SUCCESS;
                                })
                        )
                        .then(Commands.literal("stop")
                                .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_NEWS)) // SM-266: admin flag checked in runAsAdmin
                                .then(Commands.argument("eventId", StringArgumentType.string())
                                        .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getActiveNewsEventIdsSuggestion(builder, true)))
                                        .executes(context -> {
                                            executeNewsAdminOp(context.getSource(), NewsAdminRequest.Op.STOP,
                                                    StringArgumentType.getString(context, "eventId"), null);
                                            return Command.SINGLE_SUCCESS;
                                        })
                                )
                        )
                        // T-093: fast-forward an active event out of its current phase
                        // (pending → ramp-up → hold → recovery → ended). Unlike stop —
                        // which cancels the event — skipping the last phase ends it
                        // normally (reversal:none bakes like a natural completion).
                        .then(Commands.literal("skipphase")
                                .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_NEWS)) // SM-266: admin flag checked in runAsAdmin
                                .then(Commands.argument("eventId", StringArgumentType.string())
                                        // Active ids only — no "all" keyword for skipphase.
                                        .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getActiveNewsEventIdsSuggestion(builder, false)))
                                        .executes(context -> {
                                            executeNewsAdminOp(context.getSource(), NewsAdminRequest.Op.SKIP_PHASE,
                                                    StringArgumentType.getString(context, "eventId"), null);
                                            return Command.SINGLE_SUCCESS;
                                        })
                                )
                        )
                        .then(Commands.literal("info")
                                .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_NEWS)) // SM-266: admin flag checked in runAsAdmin
                                .then(Commands.argument("eventId", StringArgumentType.string())
                                        .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getNewsEventIdsSuggestion(builder)))
                                        .executes(context -> {
                                            executeNewsAdminOp(context.getSource(), NewsAdminRequest.Op.INFO,
                                                    StringArgumentType.getString(context, "eventId"), null);
                                            return Command.SINGLE_SUCCESS;
                                        })
                                )
                        )
                        .then(Commands.literal("enable")
                                .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_NEWS)) // SM-266: admin flag checked in runAsAdmin
                                .then(Commands.argument("eventId", StringArgumentType.string())
                                        // Only disabled ids are useful enable targets
                                        .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getNewsEventIdsSuggestionFiltered(builder, false)))
                                        .executes(context -> {
                                            executeNewsAdminOp(context.getSource(), NewsAdminRequest.Op.SET_ENABLED,
                                                    StringArgumentType.getString(context, "eventId"), null, true);
                                            return Command.SINGLE_SUCCESS;
                                        })
                                )
                        )
                        .then(Commands.literal("disable")
                                .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_NEWS)) // SM-266: admin flag checked in runAsAdmin
                                .then(Commands.argument("eventId", StringArgumentType.string())
                                        // Only enabled ids are useful disable targets
                                        .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getNewsEventIdsSuggestionFiltered(builder, true)))
                                        .executes(context -> {
                                            executeNewsAdminOp(context.getSource(), NewsAdminRequest.Op.SET_ENABLED,
                                                    StringArgumentType.getString(context, "eventId"), null, false);
                                            return Command.SINGLE_SUCCESS;
                                        })
                                )
                        )
                        .then(Commands.literal("resetcooldown")
                                .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_NEWS)) // SM-266: admin flag checked in runAsAdmin
                                .then(Commands.argument("eventId", StringArgumentType.string())
                                        .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getNewsEventIdsSuggestion(builder)))
                                        .executes(context -> {
                                            executeNewsAdminOp(context.getSource(), NewsAdminRequest.Op.RESET_COOLDOWN,
                                                    StringArgumentType.getString(context, "eventId"), null);
                                            return Command.SINGLE_SUCCESS;
                                        })
                                )
                        )
                        // T-082 scheduler subtree — all three verbs map onto the single
                        // SET_SCHEDULER op (show = pure query payload, reset = negative
                        // per-value sentinel / resetAll flag), so slave routing and the
                        // admin audit work exactly like the other news admin commands.
                        .then(Commands.literal("scheduler")
                                .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_NEWS)) // SM-266: admin flag checked in runAsAdmin
                                .then(Commands.literal("show")
                                        .executes(context -> {
                                            executeNewsSchedulerOp(context.getSource(),
                                                    NewsAdminRequest.SchedulerInput.query());
                                            return Command.SINGLE_SUCCESS;
                                        })
                                )
                                .then(Commands.literal("set")
                                        .then(Commands.argument("key", StringArgumentType.word())
                                                .suggests((context, builder) -> getSchedulerKeySuggestion(builder))
                                                // longArg(1): 0/negative values are rejected by
                                                // brigadier already (negative = internal reset
                                                // sentinel, must never come from user input).
                                                .then(Commands.argument("value", LongArgumentType.longArg(1))
                                                        .executes(context -> {
                                                            executeNewsSchedulerSet(context.getSource(),
                                                                    StringArgumentType.getString(context, "key"),
                                                                    LongArgumentType.getLong(context, "value"));
                                                            return Command.SINGLE_SUCCESS;
                                                        })
                                                )
                                        )
                                )
                                .then(Commands.literal("reset")
                                        // No key: reset ALL overrides back to the file values.
                                        .executes(context -> {
                                            executeNewsSchedulerOp(context.getSource(),
                                                    new NewsAdminRequest.SchedulerInput(
                                                            null, null, null, null, true));
                                            return Command.SINGLE_SUCCESS;
                                        })
                                        .then(Commands.argument("key", StringArgumentType.word())
                                                .suggests((context, builder) -> getSchedulerKeySuggestion(builder))
                                                .executes(context -> {
                                                    // -1 = per-value reset sentinel (see SchedulerInput).
                                                    executeNewsSchedulerSet(context.getSource(),
                                                            StringArgumentType.getString(context, "key"), -1L);
                                                    return Command.SINGLE_SUCCESS;
                                                })
                                        )
                                )
                        )
                        // T-099 world-event registry subtree — both verbs map onto the
                        // appended REGISTRY_LIST/REGISTRY_CLEAR ops of the single
                        // NewsAdminRequest, so slave routing and the admin audit work
                        // exactly like the other news admin commands. The clear target
                        // travels in the eventId field; "key" mode is flagged via the
                        // (otherwise unused) market field — see NewsAdminRequest.
                        .then(Commands.literal("registry")
                                .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_NEWS)) // SM-266: admin flag checked in runAsAdmin
                                .then(Commands.literal("list")
                                        .executes(context -> {
                                            executeNewsAdminOp(context.getSource(),
                                                    NewsAdminRequest.Op.REGISTRY_LIST, null, null);
                                            return Command.SINGLE_SUCCESS;
                                        })
                                )
                                .then(Commands.literal("clear")
                                        // Literal subtrees ("all", "key") take precedence
                                        // over the generic eventId argument in brigadier.
                                        .then(Commands.literal("all")
                                                .executes(context -> {
                                                    executeNewsAdminOp(context.getSource(),
                                                            NewsAdminRequest.Op.REGISTRY_CLEAR,
                                                            NewsAdminRequest.REGISTRY_CLEAR_ALL, null);
                                                    return Command.SINGLE_SUCCESS;
                                                })
                                        )
                                        .then(Commands.literal("key")
                                                .then(Commands.argument("key", StringArgumentType.string())
                                                        .executes(context -> {
                                                            executeNewsAdminOp(context.getSource(),
                                                                    NewsAdminRequest.Op.REGISTRY_CLEAR,
                                                                    StringArgumentType.getString(context, "key"),
                                                                    NewsAdminRequest.REGISTRY_CLEAR_KEY_MODE);
                                                            return Command.SINGLE_SUCCESS;
                                                        })
                                                )
                                        )
                                        .then(Commands.argument("eventId", StringArgumentType.string())
                                                .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getNewsEventIdsSuggestion(builder)))
                                                .executes(context -> {
                                                    executeNewsAdminOp(context.getSource(),
                                                            NewsAdminRequest.Op.REGISTRY_CLEAR,
                                                            StringArgumentType.getString(context, "eventId"), null);
                                                    return Command.SINGLE_SUCCESS;
                                                })
                                        )
                                )
                        )
                )
                // /stockmarket backup pause|resume|status  (T-141, issue #79)
                // Op-only quiescence controls for external filesystem backup scripts.
                // The db-worker pause path avoids torn SQLite snapshots by committing
                // the current transaction and parking on a CountDownLatch inside the
                // single-thread db-worker executor. Because the executor is single-
                // threaded, no further writes execute until 'resume'. A 120s safety
                // timeout auto-resumes to prevent softlock if the operator forgets.
                // Master-only: all DB writes happen on the master server.
                .then(Commands.literal("backup")
                        .requires(source -> PermissionCompat.hasPermission(source, StockMarketPermissions.COMMAND_BACKUP, StockMarketPermissions.FALLBACK_LEVEL)) // Op, level 2
                        .then(Commands.literal("pause")
                                .executes(context -> {
                                    CommandSourceStack source = context.getSource();
                                    if (!isMaster()) {
                                        source.sendFailure(Component.translatable(
                                                "commands.stockmarket.backup.master_only"));
                                        return Command.SINGLE_SUCCESS;
                                    }
                                    DatabaseManager db = BACKEND_INSTANCES.DATABASE_MANAGER;
                                    boolean submitted = db.pauseForBackup(DatabaseManager.PAUSE_TIMEOUT_MS);
                                    if (submitted) {
                                        // The actual "paused for backup" log line is emitted by
                                        // the db-worker when the pause job starts running (i.e.
                                        // queued writes have drained). Feedback here is only the
                                        // "submitted" ack — backup scripts wait for the log line.
                                        source.sendSuccess(() -> Component.translatable(
                                                "commands.stockmarket.backup.pause_submitted"), true);
                                    } else {
                                        source.sendFailure(Component.translatable(
                                                "commands.stockmarket.backup.already_paused"));
                                    }
                                    return Command.SINGLE_SUCCESS;
                                })
                        )
                        .then(Commands.literal("resume")
                                .executes(context -> {
                                    CommandSourceStack source = context.getSource();
                                    if (!isMaster()) {
                                        source.sendFailure(Component.translatable(
                                                "commands.stockmarket.backup.master_only"));
                                        return Command.SINGLE_SUCCESS;
                                    }
                                    DatabaseManager db = BACKEND_INSTANCES.DATABASE_MANAGER;
                                    boolean released = db.resumeFromBackup();
                                    if (released) {
                                        // "resumed" log line comes from the worker itself.
                                        source.sendSuccess(() -> Component.translatable(
                                                "commands.stockmarket.backup.resumed"), true);
                                    } else {
                                        source.sendFailure(Component.translatable(
                                                "commands.stockmarket.backup.not_paused"));
                                    }
                                    return Command.SINGLE_SUCCESS;
                                })
                        )
                        .then(Commands.literal("status")
                                .executes(context -> {
                                    CommandSourceStack source = context.getSource();
                                    if (!isMaster()) {
                                        source.sendFailure(Component.translatable(
                                                "commands.stockmarket.backup.master_only"));
                                        return Command.SINGLE_SUCCESS;
                                    }
                                    DatabaseManager db = BACKEND_INSTANCES.DATABASE_MANAGER;
                                    if (db.isPausedForBackup()) {
                                        final String elapsedSecString = String.valueOf(db.getPauseElapsedMs() / 1000L);
                                        source.sendSuccess(() -> Component.translatable(
                                                "commands.stockmarket.backup.status_paused",
                                                elapsedSecString), false);
                                    } else {
                                        source.sendSuccess(() -> Component.translatable(
                                                "commands.stockmarket.backup.status_running"), false);
                                    }
                                    return Command.SINGLE_SUCCESS;
                                })
                        )
                )
                // /stockmarket stuckmoney list                          - SM-542: money locked without an order (changes nothing)
                // /stockmarket stuckmoney release <account> <item>      - watch it for a minute, then ask to confirm
                // /stockmarket stuckmoney confirm <account> <item>
                .then(Commands.literal("stuckmoney")
                        .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_MANAGE)) // SM-266: admin flag checked in runAsAdmin
                        .then(Commands.literal("list")
                                .executes(context -> {
                                    CommandSourceStack source = context.getSource();
                                    stuckMoney(source, check -> check.list(reply(source)));
                                    return Command.SINGLE_SUCCESS;
                                }))
                        .then(stuckMoneySlot("release"))
                        .then(stuckMoneySlot("confirm")))
                // /stockmarket open <market>  /  /stockmarket close <market>
                // Manual trading-hours override: forces the market open/closed until its next
                // scheduled transition. Brigadier always prefers an exact literal match over
                // the generic <market> argument below, and market names are suggested quoted
                // (or as numeric IDs), so "open"/"close" never collide with a market name.
                .then(Commands.literal("open")
                        .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_MARKET)) // SM-266: admin flag checked in runAsAdmin
                        .then(Commands.argument("market", StringArgumentType.string())
                                .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getMarketNamesSuggestion(builder)))
                                .executes(context -> {
                                    setTradingOverride(context.getSource(), StringArgumentType.getString(context, "market"), true);
                                    return Command.SINGLE_SUCCESS;
                                })
                        )
                )
                .then(Commands.literal("close")
                        .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_MARKET)) // SM-266: admin flag checked in runAsAdmin
                        .then(Commands.argument("market", StringArgumentType.string())
                                .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getMarketNamesSuggestion(builder)))
                                .executes(context -> {
                                    setTradingOverride(context.getSource(), StringArgumentType.getString(context, "market"), false);
                                    return Command.SINGLE_SUCCESS;
                                })
                        )
                )
                // /stockmarket <market> remove
                // Admin fallback to delete a market without the management GUI.
                // The market is addressed purely by its registry name (e.g. "minecraft:iron_ingot",
                // quotes required because of the ':') or by its numeric ItemID — never by an
                // ItemStack — so even "broken" markets whose item can no longer be resolved
                // (e.g. items with volatile data components) can be deleted.
                .then(Commands.argument("market", StringArgumentType.string())
                        .requires(source -> StockMarketPermissions.canUseFlagGatedCommand(source, StockMarketPermissions.COMMAND_MARKET)) // SM-266: admin flag checked in runAsAdmin
                        .suggests((context, builder) -> forAdmins(context.getSource(), builder, () -> getMarketNamesSuggestion(builder)))
                        .then(Commands.literal("remove")
                                .executes(context -> {
                                    CommandSourceStack source = context.getSource();
                                    String marketArg = StringArgumentType.getString(context, "market");
                                    removeMarket(source, marketArg);
                                    return Command.SINGLE_SUCCESS;
                                })
                        )
                )
                // T-229: /stockmarket discord reload|status from ModUtilities (permission node and level 3 built in).
                // Status shows every mod's Discord routing; on a slave it says the master sends the posts.
                .then(DiscordWebhooks.command())
        );
    }

    /**
     * SM-266: the single StockMarket-admin gate of the flag-gated admin commands ({@code manage}, {@code preset},
     * {@code news} admin subcommands, {@code open|close <market>}, {@code <market> remove}; see
     * {@link StockMarketPermissions#FLAG_GATED_NODES}). Every one of them routes through here, so the check runs once.
     * <ul>
     *   <li>Non-player sources (console, command blocks) already passed the op-level {@code requires} check and run
     *       {@code action} right away.</li>
     *   <li>A player runs {@code action} only if they have the StockMarket admin flag ({@code /stockmarket op}), server
     *       op or not. The flag lives on the master, so on a slave this asks the master
     *       ({@code isStockmarketAdminAsync}); a slave without a master connection fails fast with the "not
     *       connected" message. Without the flag the player gets {@link #adminRefusalKey()}; if the master gives
     *       no answer, {@code message.stockmarket.command_async_failed}.</li>
     * </ul>
     *
     * @param source the command source
     * @param action the command's actual work; always runs on the server main thread
     * @return future resolving to {@code true} if {@code action} ran
     */
    public static CompletableFuture<Boolean> runAsAdmin(CommandSourceStack source, Runnable action) {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            // SM-333: every action here is forwarded to the master without a player, and an untrusted slave's
            // call is refused with a notice to every player on the slave. Tell only the command source instead.
            if (isSlaveServer() && Boolean.FALSE.equals(SlaveTrustCache.get())) {
                source.sendFailure(Component.translatable("message.stockmarket.command_slave_untrusted"));
                return CompletableFuture.completedFuture(false);
            }
            action.run();
            return CompletableFuture.completedFuture(true);
        }
        if (!MultiServerUtils.canInteractWithStockMarket(player.getUUID()))
            return CompletableFuture.completedFuture(false);
        MinecraftServer server = source.getServer();
        CompletableFuture<Boolean> ran = new CompletableFuture<>();
        // On the master the future is already complete and server.execute runs inline on the main thread.
        BACKEND_INSTANCES.MARKET_MANAGER.getAsync().isStockmarketAdminAsync(player.getUUID())
                .whenComplete((isAdmin, failure) -> server.execute(() -> {
                    if (failure != null) {
                        BACKEND_INSTANCES.LOGGER.error("[StockMarketCommands] Admin check failed for " + player.getName().getString(), failure);
                        source.sendFailure(Component.translatable("message.stockmarket.command_async_failed", player.getName().getString()));
                        ran.complete(false);
                    } else if (player.hasDisconnected()) {
                        ran.complete(false); // logged off while waiting for the master
                    } else if (!Boolean.TRUE.equals(isAdmin)) {
                        source.sendFailure(Component.translatable(adminRefusalKey()));
                        ran.complete(false);
                    } else {
                        action.run();
                        ran.complete(true);
                    }
                }));
        return ran;
    }

    /**
     * SM-312: the message key a player gets when {@link #runAsAdmin} refuses them. The master answers an untrusted
     * slave's admin-flag read empty (T-239, {@code NetworkGate}), so there even a flagged admin is refused; telling
     * them "admins only" would be misleading. On a slave the master has reported as untrusted
     * ({@link SlaveTrustCache}) the player gets {@code message.stockmarket.command_slave_untrusted} instead. While the
     * trust state is unknown (cache empty) the generic message stays.
     *
     * @return {@code message.stockmarket.command_slave_untrusted} on a known-untrusted slave, otherwise
     *         {@code message.stockmarket.command_admin_only}
     */
    public static String adminRefusalKey() {
        return isSlaveServer() && Boolean.FALSE.equals(SlaveTrustCache.get())
                ? "message.stockmarket.command_slave_untrusted"
                : "message.stockmarket.command_admin_only";
    }

    /**
     * Used by the dev-only test commands (DevBootstrap) when they are registered.
     *
     * @return {@code true} if this server runs the slave market manager (no sync market access)
     */
    public static boolean isSlaveServer() {
        return BACKEND_INSTANCES != null
                && BACKEND_INSTANCES.MARKET_MANAGER != null
                && BACKEND_INSTANCES.MARKET_MANAGER.getSync() == null;
    }


    private static Consumer<Component> reply(CommandSourceStack source) {
        return message -> source.sendSuccess(() -> message, false);
    }

    /** SM-542: only on the master (no request leads there, so no slave can ask), only for StockMarket admins. */
    private static void stuckMoney(CommandSourceStack source,
                                   Consumer<net.kroia.stockmarket.stockmarket.stuckmoney.StuckMoneyRelease> action) {
        if (!isMaster()) {
            source.sendFailure(Component.translatable("message.stockmarket.command_master_only"));
            return;
        }
        // "/execute as <entity>" keeps the op level but has no admin flag to check, only the console has none
        if (source.getPlayer() == null && source.getEntity() != null) {
            source.sendFailure(Component.translatable("message.stockmarket.command_admin_only"));
            return;
        }
        runAsAdmin(source, () -> action.accept(
                BACKEND_INSTANCES.MARKET_MANAGER.getServerMarketManager().getStuckMoneyRelease()));
    }

    private static com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> stuckMoneySlot(String step) {
        return Commands.literal(step).then(Commands.argument("account", IntegerArgumentType.integer(0))
                .suggests((context, builder) -> forAdmins(context.getSource(), builder,
                        () -> getStuckMoneySuggestion(builder, null)))
                .then(Commands.argument("item", StringArgumentType.string())
                        .suggests((context, builder) -> forAdmins(context.getSource(), builder,
                                () -> getStuckMoneySuggestion(builder, IntegerArgumentType.getInteger(context, "account"))))
                        .executes(context -> {
                            CommandSourceStack source = context.getSource();
                            int account = IntegerArgumentType.getInteger(context, "account");
                            String itemArg = StringArgumentType.getString(context, "item");
                            stuckMoney(source, check -> {
                                var admin = check.adminOf(source);
                                // only the trading currency can be released
                                ItemID currency = BACKEND_INSTANCES.MARKET_MANAGER.getSync().getTradingCurrencyID();
                                if (!itemArg.equals(currency.getName()) && !itemArg.equals(String.valueOf(currency.getShort()))) {
                                    source.sendFailure(Component.translatable("commands.stockmarket.stuckmoney.money_only"));
                                    return;
                                }
                                var slot = new net.kroia.stockmarket.stockmarket.stuckmoney.StuckMoneyRelease.Slot(account,
                                        net.kroia.banksystem.util.ItemIDManager.resolveAlias(currency));
                                if (step.equals("release"))
                                    check.release(admin, slot, reply(source));
                                else
                                    check.confirm(admin, slot, reply(source));
                            });
                            return Command.SINGLE_SUCCESS;
                        })));
    }

    /** SM-542: the accounts with releasable money, or (with an account) the currency item. */
    private static CompletableFuture<Suggestions> getStuckMoneySuggestion(SuggestionsBuilder builder, @Nullable Integer account) {
        // NeoForge asks for console completions off the server thread
        return net.kroia.stockmarket.stockmarket.marketmanager.ServerMarketManager.onServerThread(() -> {
            if (isMaster()) {
                if (account != null)
                    builder.suggest("\"" + BACKEND_INSTANCES.MARKET_MANAGER.getSync().getTradingCurrencyID().getName() + "\"");
                else if (!BACKEND_INSTANCES.DATA_MANAGER.isTradingDataBlocked())
                    for (var row : BACKEND_INSTANCES.MARKET_MANAGER.getServerMarketManager().getStuckMoneyRelease().read(null))
                        if (row.status() == net.kroia.stockmarket.stockmarket.stuckmoney.StuckMoney.Status.STUCK)
                            builder.suggest(row.slot().account());
            }
            return builder.build();
        });
    }

    /**
     * Captures the executing player's main-hand ItemStack as a new market preset.
     * <p>
     * The stack is serialized through {@link MarketPreset#serializeItemStack(ItemStack)},
     * which already normalizes volatile components (BankSystem's
     * {@code VolatileItemComponents.normalize}) — no extra normalization happens here.
     * The new preset receives the same default price/abundance values a GUI-created
     * preset gets (see {@code PresetEditorTab.onItemSelectedFromPicker}: 10.0 / 10.0)
     * and is persisted via {@link MarketPresetManager#addOrReplaceCategory}, the exact
     * server-side path the GUI's SaveCategory request lands in
     * ({@code AsyncPresetManager.Request.handleOnMasterServer}). Clients always pull
     * preset categories from the server when opening the editor/creation UI, so no
     * extra push is needed for them to see the new preset.
     * <p>
     * Preset editing is master-only (the preset request handler rejects SaveCategory
     * from slave servers), so on a slave this command fails with a translatable
     * message instead of writing to the slave's local preset files.
     *
     * @param source       the command source; must be a player (the main hand is read from it)
     * @param categoryName target preset category; created on the fly if it does not exist yet
     * @param presetName   optional display name for the preset — applied as a custom name
     *                     component on the captured stack; {@code null} keeps the item's
     *                     normal hover name
     */
    private static void addHeldItemPreset(CommandSourceStack source, String categoryName, @Nullable String presetName)
    {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.translatable("message.stockmarket.command_preset_add_not_player"));
            return;
        }
        if (!isMaster()) {
            // Preset persistence lives on the master; the GUI request path rejects
            // SaveCategory from slaves too. Fail cleanly instead of corrupting state.
            source.sendFailure(Component.translatable("message.stockmarket.command_preset_add_master_only"));
            return;
        }

        ItemStack held = player.getMainHandItem();
        if (held.isEmpty()) {
            source.sendFailure(Component.translatable("message.stockmarket.command_preset_add_hand_empty"));
            return;
        }

        // Work on a copy so the player's actual stack is never mutated.
        ItemStack stack = held.copy();
        if (presetName != null && !presetName.isBlank()) {
            // The preset's display name is represented by the stack's custom name component.
            stack.set(DataComponents.CUSTOM_NAME, Component.literal(presetName));
        }

        // Serialize (includes volatile-component normalization — do not normalize again).
        JsonObject serialized = MarketPreset.serializeItemStack(stack);
        String itemId = serialized.get("id").getAsString();
        if (itemId.equals("minecraft:air")) {
            source.sendFailure(Component.translatable("message.stockmarket.command_preset_add_failed"));
            return;
        }
        JsonObject components = serialized.has("components") ? serialized.getAsJsonObject("components") : null;
        // Same defaults as a preset created through the GUI item picker (PresetEditorTab).
        MarketPreset newPreset = new MarketPreset(itemId, components, 10.0f, 100.0f); // price 10, abundance 100
        String displayName = stack.getHoverName().getString();

        MarketPresetManager presetManager = BACKEND_INSTANCES.PRESET_MANAGER;
        MarketPresetCategory category = presetManager.getCategory(categoryName);
        boolean createdCategory = category == null;
        if (createdCategory) {
            category = new MarketPresetCategory(categoryName, List.of());
        }

        // Reject duplicates by unique key (itemId + component hash) — no silent replace.
        if (category.findPresetByKey(newPreset.getUniqueKey()) != null) {
            source.sendFailure(Component.translatable(
                    "message.stockmarket.command_preset_add_duplicate", displayName, categoryName));
            return;
        }

        category.getPresets().add(newPreset);
        // Same add/save path as the GUI's SaveCategory request handler: updates the
        // in-memory category list and writes the category's JSON file.
        if (!presetManager.addOrReplaceCategory(category, DataManager.getPresetPath())) {
            category.getPresets().remove(newPreset);
            source.sendFailure(Component.translatable("message.stockmarket.preset_category_refused", categoryName));
            return;
        }

        if (createdCategory) {
            source.sendSuccess(() -> Component.translatable(
                    "message.stockmarket.command_preset_add_category_created", categoryName), true);
        }
        source.sendSuccess(() -> Component.translatable(
                "message.stockmarket.command_preset_added", displayName, categoryName), true);
    }

    /**
     * SM-554: the suggestions of the admin commands name running news, disabled events, presets and markets, so only
     * the StockMarket admins (and non-player sources) get them; everybody else gets none. Asks the master on a slave.
     *
     * @param source  the source asking for completions
     * @param builder the suggestion builder provided by brigadier
     * @param suggest builds the suggestions; only called for an admin
     * @return the suggestions, empty for other players or when the master gives no answer
     */
    private static CompletableFuture<Suggestions> forAdmins(CommandSourceStack source, SuggestionsBuilder builder,
                                                            java.util.function.Supplier<CompletableFuture<Suggestions>> suggest)
    {
        ServerPlayer player = source.getPlayer();
        if (player == null) return suggest.get();
        return BACKEND_INSTANCES.MARKET_MANAGER.getAsync().isStockmarketAdminAsync(player.getUUID())
                .exceptionally(failure -> false)
                .thenCompose(admin -> Boolean.TRUE.equals(admin) ? suggest.get() : builder.buildFuture());
    }

    /**
     * Suggests all existing preset category names for the {@code <category>} argument
     * of {@code /stockmarket preset add}.
     * <p>
     * Names are suggested in quotes (same pattern as {@link #getMarketNamesSuggestion})
     * so category names containing spaces or other special characters stay valid for
     * the brigadier string() argument type. The local sync preset manager is available
     * on both master and slave servers, so suggestions never need a network round-trip.
     *
     * @param builder the suggestion builder provided by brigadier
     * @return a future completing with the category name suggestions
     */
    private static CompletableFuture<Suggestions> getPresetCategoryNamesSuggestion(SuggestionsBuilder builder)
    {
        MarketPresetManager presetManager = BACKEND_INSTANCES == null ? null : BACKEND_INSTANCES.PRESET_MANAGER;
        if (presetManager != null) {
            for (MarketPresetCategory category : presetManager.getCategories()) {
                builder.suggest("\"" + category.getCategory() + "\"");
            }
        }
        return CompletableFuture.completedFuture(builder.build());
    }

    /**
     * Resolves a user-entered market identifier to exactly one market and hands it to
     * {@code onResolved}.
     * <p>
     * A market matches if its registry name (e.g. "minecraft:iron_ingot") or its
     * numeric ItemID equals {@code marketArg}. Broken markets whose item can no
     * longer be resolved report their numeric ItemID as their name, so they are
     * addressable by that number. If nothing or more than one market matches, a
     * translatable failure is sent to {@code source} and {@code onResolved} is not called.
     * <p>
     * Uses the async market manager, so it works on both master and slave servers.
     * {@code onResolved} may run on a network thread - dispatch feedback via
     * {@code server.execute}.
     *
     * @param source     the command source to send failure feedback to
     * @param marketArg  the market registry name or numeric ItemID entered by the user
     * @param onResolved called with the single matching market ID
     */
    private static void resolveMarket(CommandSourceStack source, String marketArg, Consumer<ItemID> onResolved)
    {
        MinecraftServer server = source.getServer();
        BACKEND_INSTANCES.MARKET_MANAGER.getAsync().getAvailableMarketIDsAsync().thenAccept(marketIDs -> {
            // Collect all markets matching the given name or numeric ItemID
            List<ItemID> matches = new ArrayList<>();
            for (ItemID marketID : marketIDs) {
                if (marketID.getName().equals(marketArg) || String.valueOf(marketID.getShort()).equals(marketArg)) {
                    matches.add(marketID);
                }
            }

            if (matches.isEmpty()) {
                server.execute(() -> source.sendFailure(
                        Component.translatable("message.stockmarket.command_market_remove_not_found", marketArg)));
                return;
            }
            if (matches.size() > 1) {
                // Multiple markets share this registry name (e.g. component variants).
                // List them as "name=id" pairs so the user can retry with the unique numeric ID.
                String candidates = matches.stream().map(ItemID::toString).collect(Collectors.joining(", "));
                server.execute(() -> source.sendFailure(
                        Component.translatable("message.stockmarket.command_market_remove_ambiguous", marketArg, candidates)));
                return;
            }
            onResolved.accept(matches.get(0));
        });
    }

    /**
     * Resolves the given market identifier (see {@link #resolveMarket}) and deletes the
     * matching market. Slaves forward the DeleteMarket request to the master.
     *
     * @param source    the command source to send success/failure feedback to
     * @param marketArg the market registry name or numeric ItemID entered by the user
     */
    private static void removeMarket(CommandSourceStack source, String marketArg)
    {
        MinecraftServer server = source.getServer();
        runAsAdmin(source, () -> resolveMarket(source, marketArg, target ->
                BACKEND_INSTANCES.MARKET_MANAGER.getAsync().deleteMarketAsync(target).thenAccept(success ->
                        server.execute(() -> {
                            if (success)
                                source.sendSuccess(() -> Component.translatable(
                                        "message.stockmarket.command_market_removed", target.getName()), true);
                            else {
                                source.sendFailure(Component.translatable(
                                        "message.stockmarket.command_market_remove_failed", target.getName()));
                                if (BACKEND_INSTANCES.INVESTMENT_MANAGER != null
                                        && BACKEND_INSTANCES.INVESTMENT_MANAGER.isLoadBlocked()) // BS-378
                                    source.sendFailure(Component.translatable(
                                            "message.stockmarket.investments_unreadable_refused"));
                            }
                        }))));
    }

    /**
     * Resolves the given market identifier (see {@link #resolveMarket}) and forces it open
     * or closed until its next scheduled trading-hours transition.
     * <p>
     * On the master the async manager returns the {@code ServerMarket} directly; on a slave
     * it returns an {@code AsyncMarket} that forwards {@code SetTradingOverride} to the
     * master without a player UUID (server-originated call). On a known-untrusted slave
     * {@link #runAsAdmin} refuses the command before anything is sent (SM-333).
     *
     * @param source    the command source to send success/failure feedback to
     * @param marketArg the market registry name or numeric ItemID entered by the user
     * @param open      {@code true} to force the market open, {@code false} to force it closed
     */
    private static void setTradingOverride(CommandSourceStack source, String marketArg, boolean open)
    {
        MinecraftServer server = source.getServer();
        runAsAdmin(source, () -> resolveMarket(source, marketArg, target ->
                BACKEND_INSTANCES.MARKET_MANAGER.getAsync().getMarketAsync(target)
                        .thenCompose(market -> market == null
                                ? CompletableFuture.completedFuture(false)
                                : market.setTradingOverrideAsync(open))
                        .thenAccept(success -> server.execute(() -> {
                            if (Boolean.TRUE.equals(success))
                                source.sendSuccess(() -> Component.translatable(open
                                        ? "message.stockmarket.command_market_trading_opened"
                                        : "message.stockmarket.command_market_trading_closed", target.getName()), true);
                            else
                                source.sendFailure(Component.translatable(
                                        "message.stockmarket.command_market_trading_failed", target.getName()));
                        }))));
    }

    /**
     * Suggests all existing market identifiers for the {@code <market>} command argument.
     * <p>
     * Registry names are suggested in quotes because they contain a ':' which the
     * brigadier string() argument type only accepts inside quotes. For markets that
     * share the same registry name the unique numeric ItemID is suggested as well,
     * so every market stays addressable. Broken markets (unresolvable item) report
     * their numeric ItemID as their name and are therefore suggested by number.
     *
     * @param builder the suggestion builder provided by brigadier
     * @return a future completing with the market name suggestions
     */
    private static CompletableFuture<Suggestions> getMarketNamesSuggestion(SuggestionsBuilder builder)
    {
        CompletableFuture<Suggestions> future = new CompletableFuture<>();
        BACKEND_INSTANCES.MARKET_MANAGER.getAsync().getAvailableMarketIDsAsync().thenAccept(marketIDs -> {
            // Count name occurrences to detect ambiguous registry names
            Map<String, Integer> nameCounts = new HashMap<>();
            for (ItemID marketID : marketIDs)
                nameCounts.merge(marketID.getName(), 1, Integer::sum);

            Set<String> suggestedNames = new HashSet<>();
            for (ItemID marketID : marketIDs) {
                String name = marketID.getName();
                if (suggestedNames.add(name))
                    builder.suggest("\"" + name + "\"");
                // Ambiguous names can't be addressed by name alone - offer the unique numeric ID
                // too, with the item's full display name as tooltip so the variants are distinguishable.
                if (nameCounts.get(name) > 1)
                    builder.suggest(String.valueOf(marketID.getShort()), getMarketDisplayName(marketID));
            }
            future.complete(builder.build());
        });
        return future;
    }

    /**
     * Builds a display name for a market's item that includes the components which tell
     * variants apart, e.g. "Enchanted Book – Sharpness V". Potions/tipped arrows already
     * carry their effect in the hover name.
     * <p>
     * Built purely from translatable {@link Component}s (resolved on the client that shows
     * the tooltip), so it is safe on a dedicated server and off the main thread: it only
     * reads the registry's template stack, never mutates it.
     *
     * @param marketID the market's ItemID
     * @return the display name; the numeric ID as literal text if the item is unknown
     */
    private static Component getMarketDisplayName(ItemID marketID)
    {
        ItemStack stack = marketID.getStackTemplate(); // read-only, no copy needed
        if (stack.isEmpty())
            return Component.literal(String.valueOf(marketID.getShort()));
        MutableComponent name = stack.getHoverName().copy();
        ItemEnchantments enchantments = stack.get(DataComponents.STORED_ENCHANTMENTS);
        if (enchantments == null || enchantments.isEmpty())
            enchantments = stack.get(DataComponents.ENCHANTMENTS);
        if (enchantments != null && !enchantments.isEmpty()) {
            name.append(" – ");
            boolean first = true;
            for (var entry : enchantments.entrySet()) {
                if (!first) name.append(", ");
                name.append(Enchantment.getFullname(entry.getKey(), entry.getIntValue()));
                first = false;
            }
        }
        return name;
    }

    /**
     * Runs one news admin operation (T-076) through the shared {@link NewsAdminRequest}
     * and prints the result to the command sender.
     * <p>
     * <b>Slave-awareness:</b> the request handles the topology itself
     * ({@link NewsAdminRequest#sendFromServerCommand}): on the master it executes
     * directly, on a slave it is forwarded to the master with the executing player's
     * UUID — so the same command works on both server types. The response future may
     * complete on a network thread, so all feedback is re-dispatched onto the server
     * main thread before printing.
     * <p>
     * The response {@code message}/{@code lines} are server-generated admin diagnostics
     * (validation report entries, event ids, factors) and are printed literally — only
     * the local failure wrappers are translatable, mirroring the preset command style.
     *
     * @param source  the command source (must be a player — the admin check needs an identity)
     * @param op      the operation to run
     * @param eventId the event id argument, or null when the op takes none
     * @param market  the optional market restriction (TRIGGER), or null
     */
    private static void executeNewsAdminOp(CommandSourceStack source, NewsAdminRequest.Op op,
                                           @Nullable String eventId, @Nullable String market)
    {
        executeNewsAdminOp(source, op, eventId, market, false);
    }

    /**
     * Same as {@link #executeNewsAdminOp(CommandSourceStack, NewsAdminRequest.Op, String, String)}
     * but with the target state for {@link NewsAdminRequest.Op#SET_ENABLED}
     * ({@code /stockmarket news enable|disable <eventId>}, T-081). All other ops ignore
     * the flag.
     *
     * @param source  the command source (must be a player — the admin check needs an identity)
     * @param op      the operation to run
     * @param eventId the event id argument, or null when the op takes none
     * @param market  the optional market restriction (TRIGGER), or null
     * @param enabled the target enabled state (SET_ENABLED only)
     */
    private static void executeNewsAdminOp(CommandSourceStack source, NewsAdminRequest.Op op,
                                           @Nullable String eventId, @Nullable String market,
                                           boolean enabled)
    {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.translatable("message.stockmarket.command_news_not_player"));
            return;
        }
        // runAsAdmin also fails fast on a slave without a master connection.
        MinecraftServer server = source.getServer();
        runAsAdmin(source, () -> BACKEND_INSTANCES.NETWORKING.NEWS_ADMIN_REQUEST
                .sendFromServerCommand(player, op, eventId, market, enabled)
                .whenComplete((response, throwable) -> server.execute(() -> {
                    if (throwable != null || response == null) {
                        // Timeout / transport failure (e.g. master connection dropped mid-request).
                        source.sendFailure(newsRequestFailure(throwable));
                        return;
                    }
                    if (response.success()) {
                        source.sendSuccess(() -> Component.literal(response.message()), false);
                    } else {
                        source.sendFailure(Component.literal(response.message()));
                    }
                    for (String line : response.lines()) {
                        source.sendSuccess(() -> Component.literal(line), false);
                    }
                })));
    }

    /** The scheduler override keys accepted by {@code /stockmarket news scheduler set|reset} (T-082). */
    private static final String[] SCHEDULER_KEYS = {
            "minSecondsBetweenEvents", "maxSecondsBetweenEvents",
            "maxActiveEventsGlobal", "maxActiveEventsPerMarket"};

    /**
     * Maps one {@code /stockmarket news scheduler set|reset <key> <value>} pair onto a
     * {@link NewsAdminRequest.SchedulerInput} and runs it — or fails locally with the
     * valid key list when the key is unknown (no server round-trip for a typo).
     * A negative {@code value} is the per-value reset sentinel; positive values are
     * range-validated server-side ({@code 0 < min <= max}, caps {@code >= 1}).
     *
     * @param source the command source (must be a player)
     * @param key    the scheduler value name (one of {@link #SCHEDULER_KEYS})
     * @param value  the value to set, or a negative number to reset that value
     */
    private static void executeNewsSchedulerSet(CommandSourceStack source, String key, long value)
    {
        // Caps are ints on the wire — clamp instead of overflowing for absurd inputs.
        Integer intValue = (int) Math.min(Integer.MAX_VALUE, Math.max(Integer.MIN_VALUE, value));
        NewsAdminRequest.SchedulerInput change = switch (key) {
            case "minSecondsBetweenEvents" ->
                    new NewsAdminRequest.SchedulerInput(value, null, null, null, false);
            case "maxSecondsBetweenEvents" ->
                    new NewsAdminRequest.SchedulerInput(null, value, null, null, false);
            case "maxActiveEventsGlobal" ->
                    new NewsAdminRequest.SchedulerInput(null, null, intValue, null, false);
            case "maxActiveEventsPerMarket" ->
                    new NewsAdminRequest.SchedulerInput(null, null, null, intValue, false);
            default -> null;
        };
        if (change == null) {
            source.sendFailure(Component.translatable("message.stockmarket.command_news_unknown_scheduler_key",
                    key, String.join(", ", SCHEDULER_KEYS)));
            return;
        }
        executeNewsSchedulerOp(source, change);
    }

    /**
     * Runs one T-082 scheduler operation ({@link NewsAdminRequest.Op#SET_SCHEDULER})
     * through the shared request — same slave routing, admin check and main-thread
     * feedback dispatch as {@link #executeNewsAdminOp}.
     *
     * @param source the command source (must be a player — the admin check needs an identity)
     * @param change the override change, or {@link NewsAdminRequest.SchedulerInput#query()}
     *               for a pure state display ({@code scheduler show})
     */
    private static void executeNewsSchedulerOp(CommandSourceStack source,
                                               NewsAdminRequest.SchedulerInput change)
    {
        ServerPlayer player = source.getPlayer();
        if (player == null) {
            source.sendFailure(Component.translatable("message.stockmarket.command_news_not_player"));
            return;
        }
        // runAsAdmin also fails fast on a slave without a master connection.
        MinecraftServer server = source.getServer();
        runAsAdmin(source, () -> BACKEND_INSTANCES.NETWORKING.NEWS_ADMIN_REQUEST
                .sendSchedulerFromServerCommand(player, change)
                .whenComplete((response, throwable) -> server.execute(() -> {
                    if (throwable != null || response == null) {
                        source.sendFailure(newsRequestFailure(throwable));
                        return;
                    }
                    if (response.success()) {
                        source.sendSuccess(() -> Component.literal(response.message()), false);
                    } else {
                        source.sendFailure(Component.literal(response.message()));
                    }
                    for (String line : response.lines()) {
                        source.sendSuccess(() -> Component.literal(line), false);
                    }
                })));
    }

    /**
     * T-227: the message for a news admin request that got no usable answer. Only a request that provably
     * never reached the master ({@link RequestNotSentException}, or no response at all) is reported as plain
     * "failed". Any other failure, above all {@code RequestOutcomeUnknownException} (no answer in time,
     * connection lost), may have been applied on the master, so the admin is told to check before retrying.
     *
     * @param throwable the failure from the request future, or null when it completed without a response
     * @return the failure message to send to the command source
     */
    private static Component newsRequestFailure(@Nullable Throwable throwable)
    {
        Throwable cause = (throwable instanceof CompletionException && throwable.getCause() != null)
                ? throwable.getCause() : throwable;
        return Component.translatable(cause == null || cause instanceof RequestNotSentException
                ? "message.stockmarket.command_news_request_failed"
                : "message.stockmarket.command_news_request_outcome_unknown");
    }

    /**
     * Suggests the four scheduler override keys for
     * {@code /stockmarket news scheduler set|reset} (T-082). Keys are static — no
     * master/slave lookup needed.
     *
     * @param builder the suggestion builder provided by brigadier
     * @return a future completing with the key suggestions
     */
    private static CompletableFuture<Suggestions> getSchedulerKeySuggestion(SuggestionsBuilder builder)
    {
        for (String key : SCHEDULER_KEYS) {
            builder.suggest(key);
        }
        return CompletableFuture.completedFuture(builder.build());
    }

    /**
     * Finds the local NewsPlugin instance for tab-completion. Only available on the
     * master server (slaves have no sync plugin manager) — suggestion helpers fall
     * back to no/minimal suggestions there, see {@link #getNewsEventIdsSuggestion}.
     *
     * @return the NewsPlugin, or null on a slave server / when no instance exists
     */
    private static @Nullable NewsPlugin findLocalNewsPlugin()
    {
        if (BACKEND_INSTANCES == null || BACKEND_INSTANCES.PLUGIN_MANAGER == null) return null;
        IServerPluginManager syncManager = BACKEND_INSTANCES.PLUGIN_MANAGER.getSync();
        if (!(syncManager instanceof ServerPluginManager pluginManager)) return null;
        for (ServerPlugin<?, ?> plugin : pluginManager.getPlugins().values()) {
            if (plugin instanceof NewsPlugin newsPlugin) {
                return newsPlugin;
            }
        }
        return null;
    }

    /**
     * Suggests the loaded news event definition ids for {@code /stockmarket news trigger}.
     * <p>
     * Suggestions come from the master's local NewsPlugin library. On a <b>slave</b> server
     * the definitions are not locally known (the library lives on the master and there is
     * no suggestion round-trip), so this deliberately falls back to no suggestions — the
     * command itself still works there via the request routing.
     *
     * @param builder the suggestion builder provided by brigadier
     * @return a future completing with the event id suggestions
     */
    private static CompletableFuture<Suggestions> getNewsEventIdsSuggestion(SuggestionsBuilder builder)
    {
        NewsPlugin plugin = findLocalNewsPlugin();
        if (plugin != null) {
            for (String id : plugin.getLibrary().getDefinitions().keySet()) {
                builder.suggest(quoteIfNeeded(id));
            }
        }
        return CompletableFuture.completedFuture(builder.build());
    }

    /**
     * Suggests news event ids filtered by their enabled state (T-081): for
     * {@code /stockmarket news disable} the currently <b>enabled</b> loaded ids, for
     * {@code /stockmarket news enable} the currently <b>disabled</b> ids — including
     * disabled ids whose definition is absent from the library, so a stale disabled
     * state stays discoverable and clearable. Same slave fallback as
     * {@link #getNewsEventIdsSuggestion} (no suggestions there).
     *
     * @param builder        the suggestion builder provided by brigadier
     * @param suggestEnabled true to suggest enabled ids (disable command),
     *                       false to suggest disabled ids (enable command)
     * @return a future completing with the filtered event id suggestions
     */
    private static CompletableFuture<Suggestions> getNewsEventIdsSuggestionFiltered(
            SuggestionsBuilder builder, boolean suggestEnabled)
    {
        NewsPlugin plugin = findLocalNewsPlugin();
        if (plugin != null) {
            if (suggestEnabled) {
                for (String id : plugin.getLibrary().getDefinitions().keySet()) {
                    if (plugin.isEventEnabled(id)) {
                        builder.suggest(quoteIfNeeded(id));
                    }
                }
            } else {
                for (String id : plugin.getDisabledEventIds()) {
                    builder.suggest(quoteIfNeeded(id));
                }
            }
        }
        return CompletableFuture.completedFuture(builder.build());
    }

    /**
     * Suggests the currently active event ids — optionally prefixed with the
     * {@code "all"} keyword — for {@code /stockmarket news stop} (with {@code "all"})
     * and {@code /stockmarket news skipphase} (ids only, T-093). Same slave fallback
     * as {@link #getNewsEventIdsSuggestion} (only {@code "all"} — when included — is
     * suggested there).
     *
     * @param builder           the suggestion builder provided by brigadier
     * @param includeAllKeyword true to additionally suggest {@link NewsAdminRequest#STOP_ALL}
     * @return a future completing with the suggestions
     */
    private static CompletableFuture<Suggestions> getActiveNewsEventIdsSuggestion(SuggestionsBuilder builder,
                                                                                  boolean includeAllKeyword)
    {
        if (includeAllKeyword) {
            builder.suggest(NewsAdminRequest.STOP_ALL);
        }
        NewsPlugin plugin = findLocalNewsPlugin();
        if (plugin != null) {
            Set<String> suggested = new HashSet<>();
            for (net.kroia.stockmarket.news.ActiveNewsEvent event : plugin.getActiveEvents()) {
                if (suggested.add(event.getDefinitionId())) {
                    builder.suggest(quoteIfNeeded(event.getDefinitionId()));
                }
            }
        }
        return CompletableFuture.completedFuture(builder.build());
    }

    /**
     * Quotes a suggestion when it contains characters the brigadier string() argument
     * type only accepts inside quotes (anything outside {@code [A-Za-z0-9_.+-]}).
     * Event ids are usually simple identifiers, but they are admin-defined free text.
     */
    private static String quoteIfNeeded(String value)
    {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean allowed = (c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')
                    || (c >= 'a' && c <= 'z') || c == '_' || c == '-' || c == '.' || c == '+';
            if (!allowed) {
                return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
            }
        }
        return value;
    }

    private static CompletableFuture<Suggestions> getPlayerNamesSuggestion(SuggestionsBuilder builder)
    {
        CompletableFuture<Suggestions> future = new CompletableFuture<>();
        BACKEND_INSTANCES.BANK_SYSTEM_API.getServerBankManager().getAsync().getBankManagerUserMapDataAsync().thenAccept(userMapData ->
        {
            userMapData.userMap().values().forEach(userData -> {
                builder.suggest("\""+ userData.userName() +"\"");
            });
            future.complete(builder.build());
        });
        return future;
    }
}
