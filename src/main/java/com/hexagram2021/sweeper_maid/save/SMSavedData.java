package com.hexagram2021.sweeper_maid.save;

import com.google.common.collect.Lists;
import com.hexagram2021.sweeper_maid.config.SMCommonConfig;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.saveddata.SavedData;

import javax.annotation.Nullable;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 清洁女仆模组存档数据类喵~
 * <p>
 * 负责管理垃圾箱数据，包括：
 * <ul>
 *     <li>存储清理后的物品到多个垃圾箱容器中喵~</li>
 *     <li>NBT 数据序列化和反序列化喵~</li>
 *     <li>垃圾箱初始化和动态调整喵~</li>
 *     <li>线程安全的垃圾箱访问喵~</li>
 * </ul>
 * </p>
 *
 * @author liudongyu
 */
public final class SMSavedData extends SavedData {
	@SuppressWarnings("java:S3008")
	@Nullable
	private static SMSavedData INSTANCE;
	/**
	 * 存档数据名称喵~
	 */
	public static final String SAVED_DATA_NAME = "SweeperMaid-SavedData";
	/**
	 * 单个容器的最大物品槽位数喵~
	 */
	private static final int MAX_CONTAINER_SIZE = 54;

	/**
	 * 垃圾箱容器列表喵~
	 */
	private final List<Dustbin> dustbins = Lists.newArrayList();
	private long nextOrder = 1;

	/**
	 * 默认构造方法喵~
	 */
	public SMSavedData() {
		super();
	}

	/**
	 * NBT 数据标签 - 物品列表喵~
	 */
	private static final String TAG_ITEMS = "Items";
	/**
	 * NBT 数据标签 - 垃圾箱列表喵~
	 */
	private static final String TAG_DUSTBINS = "Dustbins";
	private static final String TAG_SLOT = "Slot";
	private static final String TAG_ORDER = "Order";
	private static final String TAG_NEXT_ORDER = "NextOrder";

	/**
	 * 从 NBT 数据加载存档数据喵~
	 *
	 * @param nbt NBT 标签喵~
	 */
	public SMSavedData(CompoundTag nbt) {
		this();
		this.nextOrder = Math.max(1L, nbt.getLong(TAG_NEXT_ORDER));
		if (nbt.contains(TAG_DUSTBINS, Tag.TAG_LIST)) {
			ListTag dustbinList = nbt.getList(TAG_DUSTBINS, Tag.TAG_COMPOUND);
			synchronized (this.dustbins) {
				this.dustbins.clear();
				for (int i = 0; i < dustbinList.size(); ++i) {
					CompoundTag dustbinTag = dustbinList.getCompound(i);
					Dustbin dustbin = new Dustbin();
					dustbin.loadItems(dustbinTag.getList(TAG_ITEMS, Tag.TAG_COMPOUND));
					this.dustbins.add(dustbin);
				}
			}
		} else if (nbt.contains(TAG_ITEMS, Tag.TAG_LIST)) {
			// 兼容 1.1.1 及更早版本的单一垃圾箱存档，旧数据将作为第一个垃圾箱加载喵~
			Dustbin legacyDustbin = new Dustbin();
			legacyDustbin.loadItems(nbt.getList(TAG_ITEMS, Tag.TAG_COMPOUND));
			synchronized (this.dustbins) {
				this.dustbins.add(legacyDustbin);
			}
		}
	}

	/**
	 * 将存档数据保存到 NBT 标签喵~
	 *
	 * @param nbt NBT 标签喵~
	 * @return 保存后的 NBT 标签喵~
	 */
	@Override
	public CompoundTag save(CompoundTag nbt) {
		synchronized (this.dustbins) {
			ListTag dustbinList = new ListTag();
			for (Dustbin dustbin : this.dustbins) {
				CompoundTag dustbinTag = new CompoundTag();
				dustbinTag.put(TAG_ITEMS, dustbin.saveItems());
				dustbinList.add(dustbinTag);
			}
			nbt.put(TAG_DUSTBINS, dustbinList);
			nbt.putLong(TAG_NEXT_ORDER, this.nextOrder);
		}
		return nbt;
	}

	/**
	 * 获取存档数据实例喵~
	 *
	 * @return 存档数据实例喵~
	 * @throws NullPointerException 如果实例尚未初始化喵~
	 */
	public static SMSavedData getInstance() {
		return Objects.requireNonNull(INSTANCE, "SMSavedData has not been initialized yet!");
	}

	/**
	 * 设置存档数据实例喵~
	 *
	 * @param in 存档数据实例喵~
	 */
	public static void setInstance(SMSavedData in) {
		INSTANCE = in;
	}

	/**
	 * 添加物品到垃圾箱喵~
	 * <p>
	 * 配置开启时先利用可用空间，全部装满后覆盖最早入箱的物品堆喵~
	 * </p>
	 *
	 * @param stack 要添加的物品堆喵~
	 */
	public void addItemToDustbin(ItemStack stack) {
		synchronized (this.dustbins) {
			if (SMCommonConfig.DUSTBIN_ORDER.get()) {
				ItemStack remaining = stack.copy();
				while (!remaining.isEmpty() && this.insertOrReplaceOldest(remaining)) {
					// 一次最多写入一个新槽，继续处理超出单槽上限的余量。
				}
				return;
			}

			// Find the first dustbin that can be added items.
			for (SimpleContainer dustbin : this.dustbins) {
				if (dustbin.canAddItem(stack)) {
					dustbin.addItem(stack);
					return;
				}
			}
		}
	}

	private boolean insertOrReplaceOldest(ItemStack remaining) {
		Dustbin emptyBin = null;
		int emptySlot = -1;
		Dustbin oldestBin = null;
		int oldestSlot = -1;
		long oldestOrder = Long.MAX_VALUE;
		int mergedIntoOldest = 0;

		for (Dustbin dustbin : this.dustbins) {
			int stackLimit = Math.min(remaining.getMaxStackSize(), dustbin.getMaxStackSize());
			for (int slot = 0; slot < dustbin.getContainerSize(); ++slot) {
				ItemStack stored = dustbin.getItem(slot);
				if (stored.isEmpty()) {
					if (emptyBin == null) {
						emptyBin = dustbin;
						emptySlot = slot;
					}
					continue;
				}

				int mergedCount = 0;
				if (ItemStack.isSameItemSameTags(stored, remaining) && stored.getCount() < stackLimit) {
					mergedCount = Math.min(stackLimit - stored.getCount(), remaining.getCount());
					stored.grow(mergedCount);
					remaining.shrink(mergedCount);
					dustbin.setChanged();
					if (remaining.isEmpty()) {
						return true;
					}
				}

				if (dustbin.orders[slot] < oldestOrder) {
					oldestOrder = dustbin.orders[slot];
					oldestBin = dustbin;
					oldestSlot = slot;
					mergedIntoOldest = mergedCount;
				}
			}
		}

		Dustbin target = emptyBin != null ? emptyBin : oldestBin;
		if (target == null) {
			return false;
		}
		if (emptyBin == null) {
			// Preserve the incoming items that were merged into the stack about to be evicted.
			remaining.grow(mergedIntoOldest);
		}
		int slot = emptyBin != null ? emptySlot : oldestSlot;
		int limit = Math.min(remaining.getMaxStackSize(), target.getMaxStackSize());
		target.setItem(slot, remaining.split(limit));
		return true;
	}

	/**
	 * 获取指定索引的垃圾箱容器喵~
	 * <p>
	 * 索引越界时返回 null，由调用方决定如何提示，避免直接抛出异常喵~
	 * </p>
	 *
	 * @param index 垃圾箱索引喵~
	 * @return 垃圾箱容器；索引越界时返回 null 喵~
	 */
	@Nullable
	public static SimpleContainer getDustbinContainer(int index) {
		SMSavedData instance = getInstance();
		synchronized (instance.dustbins) {
			if (index < 0 || index >= instance.dustbins.size()) {
				return null;
			}
			return instance.dustbins.get(index);
		}
	}

	/**
	 * 访问垃圾箱列表喵~
	 * <p>
	 * 以线程安全的方式访问垃圾箱列表，并标记数据为已修改喵~
	 * </p>
	 *
	 * @param consumer 访问垃圾箱列表的消费者函数喵~
	 */
	public void accessDustbins(Consumer<List<? extends SimpleContainer>> consumer) {
		synchronized (this.dustbins) {
			consumer.accept(this.dustbins);
		}
		this.setDirty();
	}

	/**
	 * 初始化垃圾箱列表喵~
	 * <p>
	 * 根据配置调整垃圾箱数量，确保与配置一致喵~
	 * 数量发生变化时标记存档为已修改，保证新建的空垃圾箱会被写入磁盘喵~
	 * </p>
	 */
	public static void initialize() {
		SMSavedData instance = getInstance();
		List<Dustbin> dustbins = instance.dustbins;

		// Initialize dustbins.
		synchronized (dustbins) {
			int expectedSize = SMCommonConfig.DUSTBIN_COUNT.get();
			if (dustbins.size() == expectedSize) {
				return;
			}
			if (dustbins.size() < expectedSize) {
				for (int i = dustbins.size(); i < expectedSize; ++i) {
					dustbins.add(instance.new Dustbin());
				}
			} else {
				do {
					dustbins.remove(dustbins.size() - 1);
				} while (dustbins.size() > expectedSize);
			}
			instance.setDirty();
		}
	}

	private final class Dustbin extends SimpleContainer {
		private final long[] orders = new long[MAX_CONTAINER_SIZE];

		private Dustbin() {
			super(MAX_CONTAINER_SIZE);
		}

		@Override
		public void setItem(int slot, ItemStack stack) {
			if (stack.isEmpty()) {
				this.orders[slot] = 0;
			} else if (stack != this.getItem(slot)) {
				this.orders[slot] = SMSavedData.this.nextOrder++;
			}
			super.setItem(slot, stack);
		}

		@Override
		public void setChanged() {
			super.setChanged();
			SMSavedData.this.setDirty();
		}

		private void loadItems(ListTag items) {
			// Legacy SimpleContainer saves contain item stacks in slot order without slot indices.
			if (items.isEmpty() || !items.getCompound(0).contains(TAG_SLOT, Tag.TAG_INT)) {
				this.fromTag(items);
				return;
			}
			for (int i = 0; i < items.size(); ++i) {
				CompoundTag tag = items.getCompound(i);
				int slot = tag.getInt(TAG_SLOT);
				if (slot < 0 || slot >= this.getContainerSize()) {
					continue;
				}
				ItemStack stack = ItemStack.of(tag);
				if (stack.isEmpty()) {
					continue;
				}
				long order = tag.getLong(TAG_ORDER);
				this.orders[slot] = order > 0 ? order : SMSavedData.this.nextOrder++;
				SMSavedData.this.nextOrder = Math.max(SMSavedData.this.nextOrder, this.orders[slot] + 1);
				super.setItem(slot, stack);
			}
		}

		private ListTag saveItems() {
			ListTag items = new ListTag();
			for (int slot = 0; slot < this.getContainerSize(); ++slot) {
				ItemStack stack = this.getItem(slot);
				if (!stack.isEmpty()) {
					CompoundTag tag = stack.save(new CompoundTag());
					tag.putInt(TAG_SLOT, slot);
					tag.putLong(TAG_ORDER, this.orders[slot]);
					items.add(tag);
				}
			}
			return items;
		}
	}
}
