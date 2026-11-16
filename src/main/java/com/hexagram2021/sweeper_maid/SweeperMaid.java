package com.hexagram2021.sweeper_maid;

import com.google.common.collect.Lists;
import com.google.common.collect.Maps;
import com.hexagram2021.sweeper_maid.command.SMCommands;
import com.hexagram2021.sweeper_maid.config.SMCommonConfig;
import com.hexagram2021.sweeper_maid.save.SMSavedData;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.ChatFormatting;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.protocol.game.ClientboundSetActionBarTextPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.ModLoadingContext;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.TickEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 清洁女仆模组主类，负责定期清理服务器中的掉落物品和多余实体喵~
 * <p>
 * 主要功能：
 * <ul>
 *     <li>定期扫描并清理服务器中的掉落物品</li>
 *     <li>将清理的物品存储到垃圾箱中供玩家查询</li>
 *     <li>支持清理额外的实体类型（如箭矢）</li>
 *     <li>提供倒计时提示和清理结果反馈</li>
 *     <li>支持物品黑名单和白名单配置</li>
 *     <li>检测并警告物品过载的区块</li>
 * </ul>
 * </p>
 *
 * @author liudongyu
 */
@SuppressWarnings("unused")
@Mod(SweeperMaid.MODID)
public class SweeperMaid {
	public static final String MODID = "sweeper_maid";
	public static final String MODNAME = "Sweeper Maid";
	public static final String VERSION = ModList.get().getModFileById(MODID).versionString();

	private static int ITEM_OVERLOAD_THRESHOLD;

	public static Runnable clean = () -> {};

	/**
	 * 构造方法：注册配置和事件监听器喵~
	 */
	public SweeperMaid() {
		ModLoadingContext.get().registerConfig(ModConfig.Type.COMMON, SMCommonConfig.getConfig());
		NeoForge.EVENT_BUS.register(this);

		clean = () -> {
			this.toSweep = true;
			this.sweepTickRemain = SMCommonConfig.ITEM_SWEEP_INTERVAL.get() * SharedConstants.TICKS_PER_SECOND;
		};
	}

	private int sweepTickRemain = 0;
	private boolean toSweep = false;

	/**
	 * 注册模组命令事件处理喵~
	 * <p>
	 * 将清洁女仆的命令注册到命令分发器中喵~
	 * </p>
	 *
	 * @param event 命令注册事件喵~
	 */
	@SubscribeEvent
	public void registerCommands(RegisterCommandsEvent event) {
		final CommandDispatcher<CommandSourceStack> dispatcher = event.getDispatcher();
		dispatcher.register(SMCommands.register());
	}

	/**
	 * 服务器刻 tick 处理：发送倒计时消息和执行清理逻辑喵~
	 * <p>
	 * 在 START 阶段发送倒计时消息，在 END 阶段执行清理操作喵~
	 * 倒计时节点：60 秒、30 秒、15 秒以及 10 秒以内每秒喵~
	 * {@code ITEM_SWEEP_INTERVAL} 为 0 时只禁用自动倒计时，手动清理仍然生效喵~
	 * </p>
	 *
	 * @param event 服务器刻 tick 事件喵~
	 */
	@SubscribeEvent
	public void onTick(TickEvent.ServerTickEvent event) {
		MinecraftServer server = event.getServer();
		if (event.phase == TickEvent.Phase.END) {
			if (this.toSweep) {
				this.toSweep = false;
				doSweeping(server);
			}
			return;
		}
		if (SMCommonConfig.ITEM_SWEEP_INTERVAL.get() == 0) {
			return;
		}
		this.prepareAndSendCountdownMessage(server);
	}

	/**
	 * 服务器启动后事件处理：初始化存档数据喵~
	 * <p>
	 * 在服务器启动后，从世界数据存储中加载或创建清洁女仆的存档数据，
	 * 并按配置数量补齐垃圾箱喵~
	 * 单机切换世界时本方法会再次触发，因此这里同时重置清理倒计时状态喵~
	 * </p>
	 *
	 * @param event 服务器启动事件喵~
	 */
	@SubscribeEvent
	public void onServerStarted(ServerStartedEvent event) {
		ITEM_OVERLOAD_THRESHOLD = SMCommonConfig.ITEM_OVERLOAD_THRESHOLD.get();
		ServerLevel world = event.getServer().getLevel(Level.OVERWORLD);
		assert world != null;
		if (!world.isClientSide) {
			SMSavedData worldData = world.getDataStorage().computeIfAbsent(new SavedData.Factory<>(SMSavedData::new, SMSavedData::new), SMSavedData.SAVED_DATA_NAME);
			SMSavedData.setInstance(worldData);
			SMSavedData.initialize();

			this.sweepTickRemain = SMCommonConfig.ITEM_SWEEP_INTERVAL.get() * SharedConstants.TICKS_PER_SECOND;
			this.toSweep = false;
		}
	}

	private static CommandSourceStack createCommandSourceStack(Player player, Level level, BlockPos blockPos) {
		return new CommandSourceStack(CommandSource.NULL, Vec3.atCenterOf(blockPos), Vec2.ZERO, (ServerLevel) level, 2, player.getName().getString(), player.getDisplayName(), level.getServer(), player);
	}

	private static void broadcastToAdmins(MinecraftServer server, Component message) {
		if (server.getGameRules().getBoolean(GameRules.RULE_SENDCOMMANDFEEDBACK)) {
			for(ServerPlayer serverplayer : server.getPlayerList().getPlayers()) {
				if (server.getPlayerList().isOp(serverplayer.getGameProfile())) {
					serverplayer.sendSystemMessage(message);
				}
			}
		}
	}

	private void prepareAndSendCountdownMessage(MinecraftServer server) {
		this.sweepTickRemain -= 1;
		if (this.sweepTickRemain <= 0) {
			this.toSweep = true;
			this.sweepTickRemain = SMCommonConfig.ITEM_SWEEP_INTERVAL.get() * SharedConstants.TICKS_PER_SECOND;
		} else if(this.sweepTickRemain == 15 * SharedConstants.TICKS_PER_SECOND || this.sweepTickRemain == 30 * SharedConstants.TICKS_PER_SECOND || this.sweepTickRemain == 60 * SharedConstants.TICKS_PER_SECOND) {
			server.getPlayerList().getPlayers().forEach(player -> {
				try {
					player.connection.send(new ClientboundSetActionBarTextPacket(ComponentUtils.updateForEntity(
							createCommandSourceStack(player, player.level(), player.blockPosition()),
							Component.literal(SMCommonConfig.MESSAGE_BEFORE_SWEEP_15_30_60.get().replaceAll("\\$1", String.valueOf(this.sweepTickRemain / SharedConstants.TICKS_PER_SECOND))).withStyle(ChatFormatting.GRAY),
							player, 0
					)));
				} catch (CommandSyntaxException ignored) {
				}
			});
		} else if(this.sweepTickRemain % SharedConstants.TICKS_PER_SECOND == 0 && this.sweepTickRemain / SharedConstants.TICKS_PER_SECOND <= 10) {
			server.getPlayerList().getPlayers().forEach(player -> {
				try {
					player.connection.send(new ClientboundSetActionBarTextPacket(ComponentUtils.updateForEntity(
							createCommandSourceStack(player, player.level(), player.blockPosition()),
							Component.literal(SMCommonConfig.MESSAGE_BEFORE_SWEEP_1_10.get().replaceAll("\\$1", String.valueOf(this.sweepTickRemain / SharedConstants.TICKS_PER_SECOND))).withStyle(ChatFormatting.GOLD),
							player, 0
					)));
				} catch (CommandSyntaxException ignored) {
				}
			});
		}
	}

	private static void doSweeping(MinecraftServer server) {
		SMSavedData instance = SMSavedData.getInstance();

		AtomicInteger droppedItems = new AtomicInteger();
		AtomicInteger extraEntities = new AtomicInteger();
		AtomicInteger blacklistedItems = new AtomicInteger();
		Map<LevelChunk, Map<String, Integer>> chunkItemCounts = Maps.newIdentityHashMap();

		server.getAllLevels().forEach(serverLevel -> {
			Iterable<Entity> entities = serverLevel.getAllEntities();
			List<Entity> killedEntities = Lists.newArrayList();

			for (Entity entity : entities) {
				if (entity instanceof ItemEntity itemEntity) {
					ItemStack itemStack = itemEntity.getItem();
					ResourceLocation itemKey = server.registryAccess().registryOrThrow(Registries.ITEM).getKey(itemStack.getItem());

					if (itemKey != null) {
						String item = itemKey.toString();

						// Make sure each entity will be processed only once.
						if (!killedEntities.contains(entity)) {
							if (SMCommonConfig.ITEM_BLACKLIST.get().contains(item)) {
								blacklistedItems.addAndGet(itemStack.getCount());
								killedEntities.add(itemEntity);
							} else if(!SMCommonConfig.ITEM_WHITELIST.get().contains(item)) {
								instance.addItemToDustbin(itemStack);
								droppedItems.addAndGet(itemStack.getCount());
								killedEntities.add(itemEntity);

								LevelChunk chunk = serverLevel.getChunkAt(entity.blockPosition());
								chunkItemCounts.computeIfAbsent(chunk, k -> Maps.newHashMap());
								Map<String, Integer> itemCounts = chunkItemCounts.get(chunk);
								itemCounts.put(item, itemCounts.getOrDefault(item, 0) + itemStack.getCount());
							}
						}
					}
				} else if(entity != null) {
					ResourceLocation typeKey = server.registryAccess().registryOrThrow(Registries.ENTITY_TYPE).getKey(entity.getType());
					if (typeKey != null) {
						String type = typeKey.toString();
						if (SMCommonConfig.EXTRA_ENTITY_TYPES.get().contains(type)) {
							extraEntities.incrementAndGet();
							killedEntities.add(entity);
						}
					}
				}
			}

			killedEntities.forEach(Entity::discard);
		});

		server.getPlayerList().getPlayers().forEach(player -> {
			try {
				player.connection.send(new ClientboundSetActionBarTextPacket(ComponentUtils.updateForEntity(
						createCommandSourceStack(player, player.level(), player.blockPosition()),
						Component.literal(SMCommonConfig.MESSAGE_AFTER_SWEEP.get()
										.replace("$1", droppedItems.toString())
										.replace("$2", extraEntities.toString())
										.replace("$3", blacklistedItems.toString()))  // 增加黑名单物品统计
								.withStyle(ChatFormatting.AQUA),
						player, 0
				)));
			} catch (CommandSyntaxException ignored) {
			}
		});


		// Generate all dustbin messages and links
		server.getPlayerList().getPlayers().forEach(player -> {
			if(SMCommonConfig.SEND_CHAT_MESSAGE_TO_NORMAL_PLAYERS.get() || server.getPlayerList().isOp(player.getGameProfile())) {
				MutableComponent message = Component.literal(SMCommonConfig.CHAT_MESSAGE_AFTER_SWEEP.get());

				instance.accessDustbins(dustbins -> {
					if (dustbins.isEmpty()) {
						return;
					}
					boolean first = true;
					for (int i = 0; i < dustbins.size(); ++i) {
						if (dustbins.get(i).isEmpty()) {
							continue;
						}
						if (first) {
							first = false;
						} else {
							message.append(Component.literal(", "));
						}
						final int dustbinIndex = i;
						message.append(Component.literal("[" + SMCommonConfig.DUSTBIN_NAME.get() + dustbinIndex + "]")
								.withStyle(style -> style.withColor(ChatFormatting.GREEN)
										.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/sweepermaid dustbin " + dustbinIndex))));
					}
				});

				player.sendSystemMessage(message);
			}
		});

		// Send overload message to players
		chunkItemCounts.forEach((chunk, itemCounts) -> itemCounts.forEach((itemKey, count) -> {
			if (count > ITEM_OVERLOAD_THRESHOLD) {
				BlockPos chunkPos = chunk.getPos().getWorldPosition();
				String overloadMessageText = SMCommonConfig.OVERLOAD_MESSAGE.get()
						.replace("$1", String.valueOf(chunkPos.getX()))
						.replace("$2", String.valueOf(chunkPos.getZ()))
						.replace("$3", String.valueOf(count))
						.replace("$4", itemKey);

				MutableComponent overloadMessage = Component.literal(overloadMessageText).withStyle(ChatFormatting.BLUE);

				broadcastToAdmins(server, overloadMessage);
			}
		}));

		instance.setDirty();
	}
}
