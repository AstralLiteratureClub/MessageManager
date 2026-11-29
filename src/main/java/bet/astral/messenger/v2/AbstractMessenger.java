package bet.astral.messenger.v2;

import bet.astral.messenger.v2.component.*;
import bet.astral.messenger.v2.delay.Delay;
import bet.astral.messenger.v2.info.MessageInfo;
import bet.astral.messenger.v2.info.MessageInfoBuilder;
import bet.astral.messenger.v2.info.MultiMessageInfo;
import bet.astral.messenger.v2.info.MultiMessageInfoBuilder;
import bet.astral.messenger.v2.source.LanguageTable;
import bet.astral.messenger.v2.source.source.LanguageSource;
import bet.astral.messenger.v2.permission.Permission;
import bet.astral.messenger.v2.placeholder.Placeholder;
import bet.astral.messenger.v2.placeholder.collection.PlaceholderCollection;
import bet.astral.messenger.v2.placeholder.hooks.PlaceholderHookManager;
import bet.astral.messenger.v2.placeholder.manager.PlaceholderManager;
import bet.astral.messenger.v2.placeholder.values.TranslationPlaceholderValue;
import bet.astral.messenger.v2.receiver.ForwardingReceiver;
import bet.astral.messenger.v2.receiver.Receiver;
import bet.astral.messenger.v2.task.IScheduler;
import bet.astral.messenger.v2.translation.TranslationKey;
import bet.astral.messenger.v2.translation.TranslationKeyRegistry;
import bet.astral.messenger.v2.utils.Randomly;
import bet.astral.more4j.tuples.Pair;
import net.kyori.adventure.text.Component;
import lombok.Getter;
import lombok.Setter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;

import java.util.*;
import java.util.function.Function;

public abstract class AbstractMessenger implements Messenger {
	@Getter
	private final Map<Locale, LanguageTable> languages = new HashMap<>();
	private final Set<Function<Object, Receiver>> receiverConverterSet = new HashSet<>();
	private final TranslationKeyRegistry translationKeyRegistry;
	private PlaceholderHookManager placeholderHookManager = PlaceholderHookManager.getGlobal();
	private PlaceholderManager placeholderManager = PlaceholderManager.create();
	private Component prefix;
	private final Random random;
	private final Logger logger;
	@Setter
	private Locale locale;
	@Getter
	@Setter
	private boolean useReceiverLocale;
	@Setter
	private boolean sendASync = false;
	@Getter
	private boolean prefixDisabled = false;
	@Getter
	private boolean prefixDisabledForNextParse;
	private boolean sendTranslationKey = true;
	public AbstractMessenger(Logger logger) {
		this(logger, Randomly.RANDOM);
	}
	public AbstractMessenger(Logger logger, Random random) {
		this.logger = logger;
		this.random = random;
		translationKeyRegistry = TranslationKeyRegistry.create();
	}

	@Override
	public void setDefaultLocale(@NotNull LanguageSource defaultLocale) {
		this.locale = defaultLocale.getLocale();
		languages.put(getLocale(), LanguageTable.of(defaultLocale));
	}

	public boolean isASync() {
		return sendASync;
	}

	public AbstractMessenger setASync(boolean sendASync) {
		this.sendASync = sendASync;
		return this;
	}

	@NotNull
	public IScheduler getAsync(){
		//noinspection DataFlowIssue
		return DefaultScheduler.ASYNC_SCHEDULER;
	}



	@Override
	public @Nullable Component parseComponent(@NotNull MessageInfo messageInfo, @NotNull ComponentType componentType, @Nullable Receiver receiver) {

		// Locale used for this parse

		Locale locale = messageInfo.getLocale();
		if (receiver != null && messageInfo.tryToUseReceiverLocale()) {
			locale = receiver.getLocale();
		}
		// Fallback to messenger locale
		if (locale == null) {
			locale = getLocale();
		}


		// Language table search
		LanguageTable table = getLanguageTable(locale);
		if (table==null){
			// Fall back to messenger locale
			locale = getLocale();
			table = getLanguageTable(locale);

			// If it cannot find a table for given locale... Then return null
			if (table==null){
				return null;
			}
		}


		// Fetch data from paired message
		Pair<ComponentBase, LanguageTable> pair = getBaseComponentAndTable(messageInfo.getTranslationKey(), locale, true);

		// Language table and base split
		LanguageTable languageTable = pair.getSecond();
		ComponentBase base = pair.getFirst();

		// Ignore if the base is not found
		if (base == null || base.isDisabled()){
			return null;
		}

		// No parts -> Empty
		if (base.getParts()==null){
			return null;
		}

		// No part which is wanted -> Ignore
		ComponentPart part = base.getParts().get(componentType);
		if (part==null){
			return null;
		}

		// Start parsing the actual component
		Component component = part.getTextComponent();
		// Placeholder mappings
		Map<String, Placeholder> placeholderMap = new HashMap<>(getPlaceholderManager().getGlobalPlaceholders());

		// Global placeholders from language table
		placeholderMap.putAll(languageTable.getPlaceholderManager().getGlobalPlaceholders());

		// From actual message info
		placeholderMap.putAll(messageInfo.getPlaceholders());


		if (base.getPlaceholders()!=null) {
			placeholderMap.putAll(base.getPlaceholders());
		}
		for (Map.Entry<String, Placeholder> entry : placeholderMap.entrySet()){
			Placeholder placeholder = entry.getValue();
			Component value = placeholder.getValue();
			if (placeholder.getValue() instanceof TranslationPlaceholderValue translationPlaceholderValue){
				//noinspection unchecked
				PlaceholderCollection collection = PlaceholderCollection.map(placeholderMap);
				collection.addAll(translationPlaceholderValue.getPlaceholders());
				value = parseComponent(translationPlaceholderValue.getTranslationKey(), locale, translationPlaceholderValue.getValueComponentType(), collection.toArray());
			}

			final Component finalValue = value;
			component = component.replaceText(b->b.match("%(?i)"+entry.getKey()+"%").replacement(finalValue));
		}

		if (!this.prefixDisabledForNextParse && this.getPrefix() != null && !this.prefixDisabled &&
				// Disable prefix from message file and message info builder
				!messageInfo.isPrefixHidden() && !part.isPrefixHidden()) {
			component = Component.empty().append(getPrefix()).append(component);
		}

		prefixDisabledForNextParse = false;
		return component;
	}

	private Map<String, Placeholder> toMap(@NotNull Collection<Placeholder> placeholders){
		Map<String, Placeholder> placeholderMap = new HashMap<>();
		for (Placeholder placeholder : placeholders){
			placeholderMap.put(placeholder.getKey(), placeholder);
		}
		return placeholderMap;
	}

	/**
	 * Returns the base component
	 * @param key translation key for the base component
	 * @param locale locale
	 * @return base component
	 */
	@Override
	public @Nullable ComponentBase getBaseComponent(@NotNull TranslationKey key, @NotNull Locale locale) {
		return getBaseComponent(key, locale, true);
	}

	/**
	 * Gets a base component from the server falling back to fallback locale if the locale does not have the given translation.
	 * @param key translation key for the base component
	 * @param locale locale
	 * @param tryFallBack should the system try
	 *                       to find a message from fall back language tables if no language was found in the language table.
	 * @return
	 */
	@Override
	public @NotNull ComponentBase getBaseComponent(@NotNull TranslationKey key, @NotNull Locale locale, boolean tryFallBack) {

		//TODO I AM AN ISSUE TO THE SOCIETY


		LanguageTable languageTable = getLanguageTable(locale);
		if (languageTable == null){
			languageTable = getLanguageTable();
		}
		if (!languageTable.getTranslationkeyRegistry().isRegistered(key)) {
			languageTable.getTranslationkeyRegistry().register(key);

			// Load the key
			loadTranslations(locale, List.of(key));

			if (languageTable.getComponent(key) == null) {
				Locale fallbackLocale = languageTable.getFallbackLocale();
				if (fallbackLocale == null) {
					ComponentBaseBuilder builder = new ComponentBaseBuilder(key);
					builder.setComponentPart(ComponentType.CHAT, ComponentPart.of(Component.translatable(key)));
					return builder.build();
				} else {
					return getBaseComponent(key, fallbackLocale, tryFallBack);
				}
			} else {
				return languageTable.getComponent(key);
			}
		} else {
			if (languageTable.getComponent(key) == null) {
				loadTranslations(locale, List.of(key));

				ComponentBaseBuilder builder = new ComponentBaseBuilder(key);
				builder.setComponentPart(ComponentType.CHAT, ComponentPart.of(Component.translatable(key)));
				return builder.build();
			}

			// This is allowed here and only here!
			return languageTable.getComponentFallBack(key);
		}
	}

	protected @NotNull Pair<ComponentBase, LanguageTable> getBaseComponentAndTable(TranslationKey translationKey, Locale locale, boolean tryFallBack){

		// Fetch language table
		LanguageTable languageTable = getLanguageTable(locale);
		if (languageTable == null){
			languageTable = getLanguageTable();
		}

		// Get standardized base component
		ComponentBase base = getBaseComponent(translationKey, locale, tryFallBack);

		// Return
		return Pair.immutable(base, languageTable);
	}

	@Override
	public @NotNull MessageInfoBuilder createMessage(@NotNull TranslationKey translation) {
		return new MessageInfoBuilder(translation).withLocale(this.getLocale()).useReceiverLocale(tryToUseReceiverLocale());
	}

	@Override
	public void send(@NotNull MessageInfo... messageInformation) throws ClassCastException {
		MultiMessageInfoBuilder multiMessageInfoBuilder = new MultiMessageInfoBuilder();
		for (MessageInfo messageInfo : messageInformation){
			multiMessageInfoBuilder.and(messageInfo);
		}
		send(multiMessageInfoBuilder.create());
	}

	@Override
	public void send(@NotNull MessageInfoBuilder... messageInformation) throws ClassCastException {
		MultiMessageInfoBuilder multiMessageInfoBuilder = new MultiMessageInfoBuilder();
		for (MessageInfoBuilder builder : messageInformation){
			multiMessageInfoBuilder.and(builder);
		}
		send(multiMessageInfoBuilder.create());
	}

	@Override
	public void send(@NotNull MultiMessageInfo... multiMessageInformation) throws ClassCastException {
		for (MultiMessageInfo info : multiMessageInformation) {
			for (MessageInfo messageInfo : info.getMessages()) {
				if (messageInfo.getReceivers().isEmpty()) { // No receivers -> Ignore receivers -> Continue
					continue;
				}

				// Loop through all component types (title, chat, hotbat)
				for (ComponentType componentType : getComponentTypeRegistry().getRegisteredComponentTypes()) {

					// Loop through receivers
					for (Object receiverObj : messageInfo.getReceivers()) {
						Receiver receiver = convertReceiver(receiverObj);

						// Receiver cannot be null
						if (receiver == null) {
							continue;
						}

						// forwarding messenger -> Forwards to multiple receivers by their own
						if (receiver instanceof ForwardingReceiver forwardingReceiver){
							for (Receiver receiver1 : forwardingReceiver) {
								// Dont send it if no perms..
								if (!receiver1.hasPermission(messageInfo.getPermission())){
									continue;
								}

								// Send to receivers
								send(receiver1, messageInfo, componentType);
							}
							// We are done with this object now
							continue;
						}

						// Dont send it if no perms..
						if (!receiver.hasPermission(messageInfo.getPermission())){
							continue;
						}

						// Okay it is a normal player receiver (or console)
						send(receiver, messageInfo, componentType);
					}
				}
			}
		}
	}

	/**
	 *
	 * @param receiver the receivers
	 * @param messageInfo
	 * @param componentType
	 */
	private void send(Receiver receiver, MessageInfo messageInfo, ComponentType componentType) {
		// Look for locale from the receiver
		Locale locale = null;
		// Try to use the locale of the player
		if (messageInfo.tryToUseReceiverLocale()) {
			locale = receiver.getLocale();

			// Welp now force using the receiver locale
		} else if (isUseReceiverLocale()) {
			locale = receiver.getLocale();

			// Use default locale
		} else {
			locale = getLocale();
		}


		// Scheduler for the message
		IScheduler scheduler = receiver.getScheduler();
		if (sendASync) {
			// Sending async always if send async is true
			scheduler = getAsync();
		}

		// Delay
		Delay delay = messageInfo.getDelay();


		// Find the base component for the actual message now. Includes CHAT, TITLE, HOTBAR, etc
		ComponentBase componentBase = getBaseComponent(messageInfo.getTranslationKey(), locale);
		if (componentBase == null || componentBase.isDisabled()) {
			// Couldn't message so checking if translation message should be sent

			/*
			if (shouldSendTranslationKey()) {
				// Don't make useless text components if the translation key already is an text component
				Component component = Component.translatable(messageInfo.getTranslationKey());

				// If delay is set -> Run it later
				if (delay.delay() > 0) {
					// Send message later
					scheduler.runLater(t -> receiver.sendMessage(component), delay);
				} else {
					// Send it now
					scheduler.run(t -> receiver.sendMessage(component));
				}
			}
			 */

			receiver.sendMessage(Component.text("ISSUE FOUND !"));
			return;
		}


		// Check if component base is empty or has no parts
		if (componentBase.getParts() == null || componentBase.getParts().isEmpty()) {

			// Check if should send debug key to the player
			if (shouldSendTranslationKey()) {
				// Don't make useless text components if the translation key already is an text component
				Component component = Component.translatable(messageInfo.getTranslationKey());

				// If delay is set -> Run it later
				if (delay.delay() > 0) {
					// Send message later
					scheduler.runLater(t -> receiver.sendMessage(component), delay);
				} else {
					// Send it now
					scheduler.run(t -> receiver.sendMessage(component));
				}
			}
			return;
		}

		// Found a delay so sending it later
		if (delay.delay() > 0) {

			scheduler.runLater(t -> {

				// Parsing the component here for updated receiver info..?
				ParsedComponentPart part = parseComponentPart(messageInfo, componentType, receiver);
				// No part shoot!
				if (part == null) {
					return;
				}

				// Sending the part now
				componentType.forward(receiver, part);
			}, delay);
		} else {
			// Sending it now
			scheduler.run(t -> {
				// Parsing the part
				ParsedComponentPart part = parseComponentPart(messageInfo, componentType, receiver);
				if (part == null) {
					return;
				}

				//Sent !
				componentType.forward(receiver, part);
			});
		}
	}

	@Override
	public @NotNull TranslationKeyRegistry getTranslationKeyRegistry() {
		return translationKeyRegistry;
	}

	@Override
	public @Nullable LanguageTable getLanguageTable(@NotNull Locale locale) {
		return languages.get(locale);
	}

	@Override
	public @NotNull LanguageTable getLanguageTable() {
		return languages.get(getLocale());
	}

	@Override
	public @NotNull ComponentTypeRegistry getComponentTypeRegistry() {
		return Messenger.super.getComponentTypeRegistry();
	}

	@Override
	public void registerLanguageTable(@NotNull Locale locale, @NotNull LanguageTable table) {
		languages.put(locale, table);
	}

	@Override
	public @NotNull Locale getLocale() {
		return locale;
	}

	@Override
	public @NotNull Locale getLocaleFromReceiver(@NotNull Receiver receiver) {
		return useReceiverLocale ? receiver.getLocale() : getLocale();
	}

	@Override
	public void registerReceiverConverter(Function<Object, Receiver> converter) {
		this.receiverConverterSet.add(converter);
	}

	@Override
	public void loadTranslations(@NotNull List<TranslationKey> translationKeys) {
		for (Locale locale : languages.keySet()){
			loadTranslations(locale, translationKeys);
		}
	}

	@Override
	public void loadTranslations(@NotNull TranslationKey[] translationKeys) {
		loadTranslations(List.of(translationKeys));
	}

	@Override
	public void loadTranslations(@NotNull Locale locale, @NotNull List<TranslationKey> translationKeys) {
		LanguageTable table = languages.get(locale);
		if (table == null) {
			return;
		}

		for (LanguageSource source : table.getAdditionalSources()) {
			source.loadAllComponents(translationKeys)
					.thenAccept((map) -> {
						map.values().stream().filter(Objects::nonNull).forEach(component -> table.addComponentBase(component.getTranslationKey(), component));
					}).join();
		}

		table.getLanguageSource().loadAllComponents(translationKeys)
				.thenAccept((map) -> {
					map.values().stream().filter(Objects::nonNull).forEach(component -> table.addComponentBase(component.getTranslationKey(), component));
				}).join();
	}

	@Override
	public void loadTranslations(@NotNull Locale locale, @NotNull TranslationKey[] translationKeys) {
		loadTranslations(locale, List.of(translationKeys));
	}

	@Override
	public Component parsePlaceholders(@NotNull Receiver receiver, @NotNull Component component, @NotNull PlaceholderHookManager hookManager) {
		return component;
	}

	@Override
	public Component parsePlaceholders(@NotNull Receiver receiver, @NotNull Component component, @NotNull Collection<? extends Placeholder> placeholders) {
		return component;
	}

	@Override
	public boolean tryToUseReceiverLocale() {
		return useReceiverLocale;
	}

	@Override
	public void setPlaceholderHookManager(@NotNull PlaceholderHookManager hookManager) {
		this.placeholderHookManager = hookManager;
	}

	@Override
	public @NotNull PlaceholderHookManager getPlaceholderHookManager() {
		return this.placeholderHookManager;
	}

	@Override
	public void setPlaceholderManager(@NotNull PlaceholderManager manager) {
		this.placeholderManager = manager;
	}

	@Override
	public @NotNull PlaceholderManager getPlaceholderManager() {
		return placeholderManager;
	}

	@Override
	public void broadcast(@Nullable Permission permission, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList, @NotNull Placeholder... placeholders) {
		this.message(broadcast(), permission, translation, placeholderList, placeholders);
	}

	@Override
	public void broadcast(@Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList, @NotNull Placeholder... placeholders) {
		this.message(broadcast(), permission, delay, translation, placeholderList, placeholders);
	}

	@Override
	public void broadcast(@Nullable Permission permission, @NotNull TranslationKey translation, @NotNull Placeholder... placeholders) {
		this.message(broadcast(), permission, translation, placeholders);
	}

	@Override
	public void broadcast(@Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Placeholder... placeholders) {
		this.message(broadcast(), permission, delay, translation, placeholders);
	}

	@Override
	public void broadcast(@Nullable Permission permission, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) {
		this.message(broadcast(), permission, translation, placeholderList);
	}

	@Override
	public void broadcast(@Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) {
		this.message(broadcast(), permission, delay, translation, placeholderList);
	}

	@Override
	public void broadcast(@Nullable Permission permission, @NotNull TranslationKey translation) {
		this.message(broadcast(), permission, translation);
	}

	@Override
	public void broadcast(@Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation) {
		this.message(broadcast(), permission, delay, translation);
	}

	@Override
	public void broadcast(@NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList, @NotNull Placeholder... placeholders) {
		this.message(broadcast(), translation, placeholderList, placeholders);
	}

	@Override
	public void broadcast(@Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList, @NotNull Placeholder... placeholders) {
		this.message(broadcast(), delay, translation, placeholderList, placeholders);
	}

	@Override
	public void broadcast(@NotNull TranslationKey translation, @NotNull Placeholder... placeholders) {
		this.message(broadcast(), translation, placeholders);
	}

	@Override
	public void broadcast(@Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Placeholder... placeholders) {
		this.message(broadcast(), delay, translation, placeholders);
	}

	@Override
	public void broadcast(@NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) {
		this.message(broadcast(), translation, placeholderList);
	}

	@Override
	public void broadcast(@Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) {
		this.message(broadcast(), delay, translation, placeholderList);
	}

	@Override
	public void message(@NotNull Receiver receiver, @Nullable Permission permission, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList, @NotNull Placeholder... placeholders) {
		createMessage(translation)
				.withReceivers(receiver)
				.withPermission(permission)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.withDelay(Delay.NONE)
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholderList)
				.withPlaceholders(placeholders)
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList, @NotNull Placeholder... placeholders) {
		createMessage(translation)
				.withReceivers(receiver)
				.withPermission(permission)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.withDelay(delay)
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholderList)
				.withPlaceholders(placeholders)
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @Nullable Permission permission, @NotNull TranslationKey translation, @NotNull Placeholder... placeholders) {
		createMessage(translation)
				.withReceivers(receiver)
				.withPermission(permission)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholders)
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Placeholder... placeholders) {
		createMessage(translation)
				.withReceivers(receiver)
				.withPermission(permission)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.withDelay(delay)
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholders)
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @Nullable Permission permission, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) {
		createMessage(translation)
				.withReceivers(receiver)
				.withPermission(permission)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholderList)
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) {
		createMessage(translation)
				.withReceivers(receiver)
				.withPermission(permission)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.withDelay(delay)
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholderList)
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @Nullable Permission permission, @NotNull TranslationKey translation) {
		createMessage(translation)
				.withReceivers(receiver)
				.withPermission(permission)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.useReceiverLocale(tryToUseReceiverLocale())
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation) {
		createMessage(translation)
				.withReceivers(receiver)
				.withPermission(permission)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.withDelay(delay)
				.useReceiverLocale(tryToUseReceiverLocale())
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList, @NotNull Placeholder... placeholders) {
		createMessage(translation)
				.withReceivers(receiver)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholderList)
				.withPlaceholders(placeholders)
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList, @NotNull Placeholder... placeholders) {
		createMessage(translation)
				.withReceivers(receiver)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.withDelay(delay)
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholderList)
				.withPlaceholders(placeholders)
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @NotNull TranslationKey translation, @NotNull Placeholder... placeholders) {
		createMessage(translation)
				.withReceivers(receiver)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholders)
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Placeholder... placeholders) {
		createMessage(translation)
				.withReceivers(receiver)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.withDelay(delay)
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholders)
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) {
		createMessage(translation)
				.withReceivers(receiver)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholderList)
				.send(this);
	}

	@Override
	public void message(@NotNull Receiver receiver, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) {
		createMessage(translation)
				.withReceivers(receiver)
				.withLocale(useReceiverLocale ? receiver.isLocaleSupported() ? receiver.getLocale() : getLocale() : getLocale())
				.withDelay(delay)
				.useReceiverLocale(tryToUseReceiverLocale())
				.withPlaceholders(placeholderList)
				.send(this);
	}

	@Override
	public void message(@NotNull Object receiver, @Nullable Permission permission, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList, @NotNull Placeholder... placeholders) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, permission, translation, placeholderList, placeholders);
	}

	@Override
	public void message(@NotNull Object receiver, @Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList, Placeholder... placeholders) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, permission, delay, translation, placeholderList, placeholders);
	}

	@Override
	public void message(@NotNull Object receiver, @Nullable Permission permission, @NotNull TranslationKey translation, @NotNull Placeholder... placeholders) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, permission, translation, placeholders);
	}

	@Override
	public void message(@NotNull Object receiver, @Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Placeholder... placeholders) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, permission, delay, translation, placeholders);
	}

	@Override
	public void message(@NotNull Object receiver, @Nullable Permission permission, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, permission, translation, placeholderList);
	}

	@Override
	public void message(@NotNull Object receiver, @Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, permission, delay, translation, placeholderList);
	}

	@Override
	public void message(@NotNull Object receiver, @Nullable Permission permission, @NotNull TranslationKey translation) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, permission, translation);
	}

	@Override
	public void message(@NotNull Object receiver, @Nullable Permission permission, @Nullable Delay delay, @NotNull TranslationKey translation) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, permission, delay, translation);
	}

	@Override
	public void message(@NotNull Object receiver, @NotNull TranslationKey translation, Iterable<? extends Placeholder> placeholderList, @NotNull Placeholder... placeholders) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, translation, placeholderList, placeholders);
	}

	@Override
	public void message(@NotNull Object receiver, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList, Placeholder... placeholders) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, delay, translation, placeholderList, placeholders);
	}

	@Override
	public void message(@NotNull Object receiver, @NotNull TranslationKey translation, @NotNull Placeholder... placeholders) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, translation, placeholders);
	}

	@Override
	public void message(@NotNull Object receiver, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Placeholder... placeholders) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, delay, translation, placeholders);
	}

	@Override
	public void message(@NotNull Object receiver, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, translation, placeholderList);
	}

	@Override
	public void message(@NotNull Object receiver, @Nullable Delay delay, @NotNull TranslationKey translation, @NotNull Iterable<? extends Placeholder> placeholderList) throws ClassCastException {
		Receiver converted = convertReceiver(receiver);
		if (converted == null){
			return;
		}
		message(converted, delay, translation, placeholderList);
	}

	@Override
	public Receiver convertReceiver(@NotNull Object object) throws ClassCastException{
		for (Function<Object, Receiver> converter : receiverConverterSet){
			Receiver receiver = converter.apply(object);
			if (receiver != null){
				return receiver;
			}
		}
		throw new ClassCastException("Couldn't find a class converter for class: "+ object.getClass().getName());
	}

	@Override
	public Logger getLogger(){
		return logger;
	}

	@Override
	public Random getRandom() {
		return random;
	}

	@Nullable
	@Override
	public Component getPrefix() {
		return prefix;
	}

	@Override
	public void setPrefix(Component prefix) {
		this.prefix = prefix;
	}

	@Override
	public Messenger disablePrefixForNextParse() {
		this.prefixDisabledForNextParse = true;
		return this;
	}
	@Override
	public Messenger enablePrefixForNextParse() {
		this.prefixDisabledForNextParse = false;
		return this;
	}


	@Override
	public Messenger enablePrefix() {
		this.prefixDisabled = false;
		return this;
	}

	@Override
	public Messenger disablePrefix() {
		this.prefixDisabled = true;
		return this;
	}

	@Override
	public boolean shouldSendTranslationKey() {
		return sendTranslationKey;
	}

	@Override
	public void setSendTranslationKey(boolean value) {
		this.sendTranslationKey = value;
	}
}
