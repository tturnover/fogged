package com.fogged.data;

import java.util.Map;

import com.fogged.Fogged;
import com.fogged.registry.ModBlocks;
import com.fogged.registry.ModEntities;
import com.fogged.registry.ModItems;

import net.minecraft.data.PackOutput;
import net.minecraft.world.item.BlockItem;
import net.neoforged.neoforge.common.data.LanguageProvider;

/**
 * Ukrainian counterpart of {@link ModLanguageProvider}; a block with no {@link #NAMES} entry keeps its English name.
 * Death lines put the verb on "туман", since Ukrainian past-tense verbs are gendered by who died.
 */
public class ModLanguageProviderUk extends LanguageProvider {

    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("fog_detector", "Детектор туману"),
            Map.entry("zone_wand", "Жезл зон"),
            Map.entry("fog_detector_extension", "Секція детектора туману"),
            Map.entry("nozzle_filter", "Фільтр туману"),
            Map.entry("air_compressor", "Повітряний компресор"),
            Map.entry("air_duct", "Повітропровід"),
            Map.entry("air_compressor_intake", "Забір повітря"),
            Map.entry("fog_clearing", "Розчищувач туману"),
            Map.entry("fog_depth", "Глибина розчищувача туману"),
            Map.entry("plodder", "Тупцюн"),
            Map.entry("snap_dog", "Клацопес"),
            Map.entry("trudger", "Важкоступ"),
            Map.entry("fog_walker", "Туманохід"));

    public ModLanguageProviderUk(PackOutput output) {
        super(output, Fogged.MODID, "uk_ua");
    }

    @Override
    protected void addTranslations() {
        addConfigTranslations();
        zoneWandTranslations();
        add("block.fogged.fog_clearing.radius", "Радіус: %s блоків");

        // Категорія JEI для перетворень блоків каламуттю (див. FoggedJeiPlugin).
        add("fogged.jei.murk_transform", "Перетворення каламуттю");
        add("fogged.jei.murk_sequence", "Послідовне перетворення каламуттю");

        add("death.attack.fog_suffocation", "Гравця %1$s поглинув туман");
        add("death.attack.fog_suffocation.player", "Гравця %1$s поглинув туман під час втечі від %2$s");
        add("death.attack.clogged_filter", "Гравця %1$s задушив забитий фільтр");
        add("death.attack.clogged_filter.player", "Гравця %1$s задушив забитий фільтр під час втечі від %2$s");

        ModBlocks.BLOCKS.getEntries()
                .forEach(holder -> add(holder.get(), name(holder.getId().getPath())));

        ModItems.ITEMS.getEntries().forEach(holder -> {
            if (holder.get() instanceof BlockItem) {
                return; // shares the block's translation key
            }
            add(holder.get(), name(holder.getId().getPath()));
        });

        ModEntities.ENTITY_TYPES.getEntries()
                .forEach(holder -> add(holder.get(), name(holder.getId().getPath())));
        createTranslations();
        tooltipTranslations();
        datapackTranslations();
    }

    private void createTranslations() {


        // The kinetic compressor is only registered with Create, so it is outside ModBlocks: named here.
        add("block.fogged.kinetic_air_compressor", "Кінетичний повітряний компресор");
        // Create goggles on an air compressor (AirCompressorCore#goggleLines).
        add("fogged.goggles.compressor", "Повітряний компресор:");
        add("fogged.goggles.losing_rate", ", втрачає %s/с");
        add("fogged.goggles.room_size", " %s блоків");
        add("fogged.goggles.filling_rate", ", наповнює %s/с");
        add("fogged.goggles.air", "Повітря:");
        add("fogged.goggles.air_value", " заповнено на %s%%");
        add("fogged.goggles.filters_value", " забруднені на %s%%, забито %s");
        add("fogged.goggles.per_second_one", "%s блоків/с");
        add("fogged.goggles.filters", "Фільтри:");
        add("fogged.goggles.air_out", "Видає повітря:");
        add("fogged.goggles.not_connected", "Не під'єднаний до компресора");
        add("fogged.goggles.state.off", "Немає живлення");
        add("fogged.goggles.state.no_intake", "Немає забору повітря");
        add("fogged.goggles.state.unfiltered", "Забір тягне каламуть: потрібен фільтр");
        add("fogged.goggles.state.clogged", "Фільтри заборів забиті: замініть їх");
        add("fogged.goggles.state.stopped", "Зупинено редстоуном");
        add("fogged.goggles.state.vented", "Відкрите повітрю: нічого тримати");
        add("fogged.display_source.air_compressor_status", "Стан компресора");
        add("fogged.display_source.air_room_fill", "Повітря в приміщенні");
        add("fogged.display_source.air_held", "Утримане повітря");
        add("fogged.display_source.air_flow", "Потік повітря");
        add("fogged.display_source.air_filter_pollution", "Забруднення фільтрів");
        add("fogged.display_source.air_clogged_filters", "Забиті фільтри");
        add("fogged.goggles.intake", "Забір повітря:");
        add("fogged.goggles.intake.air", "Тягне:");
        add("fogged.goggles.intake.clean", "Чисте повітря");
        add("fogged.goggles.intake.filtered", "Каламуть, відфільтрована");
        add("fogged.goggles.intake.murk", "Каламуть: потрібен фільтр");
        add("fogged.goggles.intake.blocked", "Отвір перекрито");
        add("fogged.goggles.intake.unknown", "...");
        add("fogged.goggles.intake.clogged", "Фільтр забитий");
        add("fogged.goggles.filter", "Фільтр:");
        add("fogged.goggles.filter.none", "Немає");
        add("fogged.goggles.filter.polluted", "Забруднено на %s%%");
        add("fogged.goggles.filter.clogged", "Забитий: замініть");
        add("fogged.goggles.air_in", "Надходить повітря:");
        add("fogged.goggles.air_in_ok", " %s блоків/с");
        add("fogged.goggles.air_in_short", " %s/%s блоків/с");
        add("fogged.goggles.air_in_none", " немає забору");
        add("fogged.goggles.state.blocked", "Вихід замуровано");
        add("fogged.goggles.state.oversize", "Приміщення завелике");
        add("fogged.goggles.state.leak", "Витік");
        add("fogged.goggles.state.pressurizing", "Нагнітання");
        add("fogged.goggles.state.sealed", "Повне");
        add("fogged.goggles.status", "Стан:");
        add("fogged.goggles.room", "Приміщення:");
        add("fogged.goggles.energy_usage", "Споживання енергії:");
        add("fogged.goggles.too_slow", "Вал надто повільний: потрібна середня швидкість");
    }

    private void tooltipTranslations() {
        add("fogged.tooltip.nozzle.condition1", "ПКМ вовняним блоком");
        add("fogged.tooltip.nozzle.behaviour1", "Стає _фільтром туману_: швидкість _вентилятора в корпусі_ задає розмір _зони дихання_.");
        add("fogged.tooltip.fog_detector.summary", "Вимірює, наскільки глибоко він стоїть _під туманом_.");
        add("fogged.tooltip.fog_detector.condition1", "Коли під туманом");
        add("fogged.tooltip.fog_detector.behaviour1", "Дає _сигнал редстоуну_, тим сильніший, що _глибше_ він стоїть.");
        add("fogged.tooltip.fog_detector.condition2", "ПКМ іншим таким же");
        add("fogged.tooltip.fog_detector.behaviour2", "_Нарощує_ колону вище.");
        add("fogged.tooltip.air_compressor.summary", "Викачує _каламуть_ із _герметичного приміщення_ й тримає його придатним для дихання.");
        add("fogged.tooltip.air_compressor.condition1", "Коли вбудований у стіну виходом усередину");
        add("fogged.tooltip.air_compressor.behaviour1", "Наповнює приміщення _чистим повітрям_ від виходу далі. Потрібен _забір повітря_ ззаду чи через повітропровід.");
        add("fogged.tooltip.air_compressor.condition2", "Коли живиться");
        add("fogged.tooltip.air_compressor.behaviour2", "Працює від _FE_ у його _боки_. Кілька в одному _приміщенні_ складаються.");
        add("fogged.tooltip.air_compressor.condition3", "Ключем по боці (Create)");
        add("fogged.tooltip.air_compressor.behaviour3", "Ставить _гніздо для вала_, щоб працювати від _обертання_.");
        add("fogged.tooltip.air_intake.summary", "Живить _компресор_ чи _повітропровід_, до якого приставлений, і тягне повітря _відкритим кінцем_. Більшим компресорам треба _більше заборів_.");
        add("fogged.tooltip.air_intake.condition1", "Коли поза каламуттю");
        add("fogged.tooltip.air_intake.behaviour1", "Бере _чисте повітря_.");
        add("fogged.tooltip.air_intake.condition2", "Коли в каламуті");
        add("fogged.tooltip.air_intake.behaviour2", "Потребує вставленого _фільтра_, що з часом _забивається_: вийміть його й _виперіть_ у воді.");
        add("fogged.tooltip.air_duct.summary", "Сам з'єднується з _сусідами_ й тягнеться прямо, точнісінько як _труба для рідин_.");
        add("fogged.tooltip.air_duct.condition1", "Коли прокладений від виходу компресора");
        add("fogged.tooltip.air_duct.behaviour1", "Несе повітря до своїх _відкритих кінців_.");
        add("fogged.tooltip.air_duct.condition2", "Коли прокладений від забору до спини компресора");
        add("fogged.tooltip.air_duct.behaviour2", "Підводить до нього повітря із _забору_.");
        add("fogged.tooltip.fog_walker.none", "Немає");
        add("fogged.tooltip.fog_walker.summary", "Мідний _водолазний костюм_ для каламуті. Його _шолом_ займає ще й _слот голови_: лиште його порожнім, щоб одягти.");
        add("fogged.tooltip.fog_walker.condition1", "Коли вдягнений, слот голови порожній");
        add("fogged.tooltip.fog_walker.behaviour1", "Ви дихаєте каламуттю крізь _вставлений фільтр_, який _набирає каламуті_, поки ви дихаєте: блок за секунду, глибше — більше. _Забитий_, він _не пропускає повітря ніде_.");
        add("fogged.tooltip.fog_walker.condition2", "Коли вдягнений під іншим шоломом");
        add("fogged.tooltip.fog_walker.behaviour2", "Власний шолом _висить при боці_: _броня_, і нічого більше.");
        add("fogged.tooltip.fog_walker.condition3", "ПКМ фільтром по ньому");
        add("fogged.tooltip.fog_walker.behaviour3", "_Вставляє_ фільтр, виймаючи той, що всередині. Годиться будь-який _фільтр забору_, крім заборонених у налаштуваннях.");
        add("fogged.tooltip.fog_walker.condition4", "ПКМ порожньою рукою по ньому");
        add("fogged.tooltip.fog_walker.behaviour4", "_Виймає фільтр_ таким забрудненим, яким він є.");
        add("advancements.fogged.root.title", "У каламуть");
        add("advancements.fogged.root.description", "Під поверхнею каламуть забирає подих. Вдягніть Туманохід із фільтром, щоб дихати в ній.");
        add("advancements.fogged.filtered.title", "Дихання крізь вовну");
        add("advancements.fogged.filtered.description", "Фільтр тримає каламуть, якою ви дихаєте, і з часом забивається. Стежте за таймером біля шкали повітря.");
        add("advancements.fogged.clogged.title", "Забився");
        add("advancements.fogged.clogged.description", "Забитий фільтр не пропускає повітря. Виперіть його: киньте у воду або пропустіть крізь вентилятор Create.");
        add("advancements.fogged.air_below.title", "Повітря внизу");
        add("advancements.fogged.air_below.description", "Ви дихаєте чистим повітрям під поверхнею. Загерметизуйте кімнату й живіть її Повітряним компресором, щоб мати своє.");
        add("advancements.fogged.scoured.title", "Забране каламуттю");
        add("advancements.fogged.scoured.description", "Речі, залишені під поверхнею, змінюються. Тримайте цінне над нею.");
        add("advancements.fogged.fog_detector.title", "Мірило каламуті");
        add("advancements.fogged.fog_detector.description", "Детектор туману дає сигнал редстоуну за глибиною каламуті над ним.");
        add("fogged.tooltip.filter.polluted_name", "%s (забруднено)");
        add("fogged.tooltip.filter.polluted", "Каламуті: %s / %s");
        add("fogged.tooltip.filter.summary", "_Фільтр_, що тримає _каламуть_. Виперіть його, і він знову _очиститься_.");
        add("fogged.tooltip.filter.condition1", "Коли мокне у воді");
        add("fogged.tooltip.filter.behaviour1", "Щосекунди трохи віддає _каламуть_: _кинутий_ у воду або поставлений так, щоб вода _торкалася боку_.");
        add("fogged.tooltip.filter.condition2", "Коли промитий вентилятором (Create)");
        add("fogged.tooltip.filter.behaviour2", "Одразу виходить _чистим_. Вовна виходить _білою_.");
        add("fogged.tooltip.filter.condition3", "Коли з нього крафтять фільтр");
        add("fogged.tooltip.filter.behaviour3", "Новий фільтр бере найгіршу _каламуть_ зі складників: крафт не _пере_.");
    }

    private void datapackTranslations() {
        add("fogged.datapack.grass_scourch", "Здирання трави");
        add("fogged.datapack.moss_scourch", "Здирання моху");
        cfg("datapacks", "Набори перетворень",
                "Перетворення, які мод везе з собою: кожне — його власний датапак і перемикач тут. Перемикач читається під час завантаження датапаків, тож зміна діє після /reload або перезаходу у світ. Світ також може вимкнути набір у власному списку датапаків, і це лишається зі світом.");
        cfg("grassScourch", "Здирання трави",
                "Кожен зарослий блок повертається до голої землі під ним: дерен стає грубою землею, і так само зарослі камінь, сланець, крейда й торф модів на біоми.");
        cfg("mossScourch", "Здирання моху",
                "Каламуть здирає мох з усього, що вкриває: блоки моху, призмох, замшілий бруківка й цегла разом зі сходами, плитами й мурами з них.");
        cfg("copperOxidation", "Окиснення міді",
                "Каламуть — це негода, тож невоскована мідь під нею вивітрюється до кінця, до окисненої. Воскованої не чіпає. Єдиний набір, видимий у JEI.");
        cfg("silverfishSuffocation", "Задуха лусківниць",
                "Під каламуттю не дихає ніхто, а лусківниці й поготів: заражений блок повертається до звичайного каменю, у якому вони ховалися.");
        cfg("coalRemover", "Вигризання вугілля",
                "Каламуть їсть вугілля. Руда повертається до породи, у якій сиділа, будь-яка вугільна руда з інших модів — через спільний тег, а вугільний блок зникає геть.");
        cfg("deadFarms", "Мертві поля",
                "Поле, до якого дісталася каламуть, гине, як риф: оброблена земля з посівом стає мертвим коралом, а посів — мертвим кораловим кущиком на ньому. Гола рілля, як і раніше, стає землею.");
        add("fogged.datapack.silverfish_suffocation", "Задуха лусківниць");
        add("fogged.datapack.coal_remover", "Вигризання вугілля");
        add("fogged.datapack.dead_farms", "Мертві поля");
        add("fogged.datapack.plant_scouring", "Здирання рослин");
        add("fogged.datapack.device_snuffing", "Гасіння пристроїв");
        add("fogged.datapack.mushroom_survival", "Живучість грибів");
        add("fogged.datapack.copper_oxidation", "Окиснення міді");
    }

    private void addConfigTranslations() {

        add("force_group.fogged.fog_buoyancy", "Плавучість у каламуті");

        add("fogged.configuration.title", "Налаштування Fogged");
        add("fogged.configuration.section.fogged.common.toml", "Ігролад Fogged");
        add("fogged.configuration.section.fogged.common.toml.title", "Ігролад Fogged");
        add("fogged.configuration.section.fogged.client.toml", "Графіка Fogged");
        add("fogged.configuration.section.fogged.client.toml.title", "Графіка Fogged");
        add("fogged.configuration.murk", "Каламуть");
        add("fogged.configuration.suffocation", "Задуха");
        add("fogged.configuration.compat", "Інші моди");
        add("fogged.configuration.pillars", "Карстові стовпи");
        add("fogged.configuration.layout", "Де вони стоять");
        add("fogged.configuration.shape", "Як вони збудовані");
        add("fogged.configuration.surface", "Чим вони вкриті");
        add("fogged.configuration.plane", "Розділова площина");
        add("fogged.configuration.motes", "Дрібні частки");
        add("fogged.configuration.dither", "Піксельний дизеринг");
        add("fogged.configuration.vapor", "Холодні випари");
        add("fogged.configuration.debug", "Налагодження");
        add("fogged.configuration.group.murkActions", "Що робить каламуть");
        add("fogged.configuration.murk.tooltip", "Де проходить поверхня, як каламуть поводиться на ній і що вона робить зі світом під нею. Спільне для сервера й клієнтів: це ігролад, а не вигляд.");
        add("fogged.configuration.suffocation.tooltip", "Що каламуть робить із тими, хто в ній дихає -- гравцями й мобами -- і наскільки гірше це стає з глибиною.");
        add("fogged.configuration.compressor", "Повітряні компресори");
        add("fogged.configuration.compressor.tooltip", "Повітряні компресори й приміщення, які вони наповнюють: як швидко наповнюють, як швидко повітря виходить крізь дірку і від чого вони працюють.");
        add("fogged.configuration.compat.tooltip", "Що каламуть робить усередині інших модів: із модами виживання, які міряють гравця, і з кораблями та машинами Sable -- чи тримає їх на собі, наскільки міцно несе і як позначає місце, де вони розрізають поверхню. Кожне значення читається лише тоді, коли той мод встановлено.");
        add("fogged.configuration.pillars.tooltip", "Кам'яні вежі, підняті від корінної породи до найвищого рівня каламуті, групами. Це генерація світу: зміни діють лише на чанки, створені після них.");
        add("fogged.configuration.layout.tooltip", "Де стоять групи і як часто вони трапляються.");
        add("fogged.configuration.shape.tooltip", "З чого збудована окрема вежа і який діапазон постатей має група.");
        add("fogged.configuration.surface.tooltip", "Усе, що лягає поверх голої скелі: її верстви, осип біля підніжжя і те, що на ній росте чи замерзає.");
        add("fogged.configuration.plane.tooltip", "Видима поверхня каламуті: її колір, піна вздовж лінії води й те, як вона зустрічає блоки, що її перетинають. Лише ваше; сервер цього не диктує.");
        add("fogged.configuration.motes.tooltip", "Частки, що дрейфують у каламуті -- той самий видих, що й у фільтра-сопла, завислий у повітрі навколо вас, щоб каламуть була місцем, де ви є, а не кольором на склі.");
        add("fogged.configuration.dither.tooltip", "Піксельний дизеринг: як площина рідшає біля камери і яке зерно має кожен розмитий край. Під шейдерпаком Iris так малюється вся каламуть.");
        add("fogged.configuration.vapor.tooltip", "Шар холодних випарів: шари імли над поверхнею, розкладені шумом на тераси, щоб площина не виглядала пласкою.");
        add("fogged.configuration.debug.tooltip", "Способи побачити, що робить рендер: сирі вигляди буферів за каламуттю, показ її стану й запис проблем сумісності в лог.");
        add("fogged.configuration.group.murkActions.tooltip", "Три вимикачі над усім, що каламуть робить із блоками й предметами; кожен керує однойменним списком нижче.");

        new ConfigLangUk(this).addAll();
    }

    // The zone wand: its name, what it says as it is used, and its help lines.
    private void zoneWandTranslations() {
        add("fogged.zone_wand.point", "Точка %s на %s %s %s");
        add("fogged.zone_wand.full", "Жезл вміщує щонайбільше %s точок");
        add("fogged.zone_wand.removed", "Зону %s видалено");
        add("fogged.zone_wand.nothing", "Точок немає, і збереженої зони тут теж");
        add("fogged.zone_wand.made_clear", "Зону %s створено: мороку в ній немає");
        add("fogged.zone_wand.made_floor", "Зону %s створено: морок опущено до y %s");
        add("fogged.zone_wand.mode_clear", "Режим: прибрати морок");
        add("fogged.zone_wand.mode_floor", "Режим: опустити морок до найнижчого обраного блока");
        add("fogged.zone_wand.radius", "Радіус %s");
        add("fogged.zone_wand.state", "Радіус %s, точок: %s, %s");
        add("fogged.zone_wand.state_clear", "прибирає морок");
        add("fogged.zone_wand.state_floor", "опускає морок");
        add("fogged.zone_wand.help1", "Застосувати на блоці: додати точку");
        add("fogged.zone_wand.help2", "Присід + застосувати на блоці: створити зону (без точок: видалити зону тут)");
        add("fogged.zone_wand.help3", "Застосувати в повітря: наступний радіус");
        add("fogged.zone_wand.help4", "Присід + застосувати в повітря: прибрати чи опустити");
    }

    /** One config option: its display name and the tooltip both screens show under it. */
    private void cfg(String key, String name, String tooltip) {
        add("fogged.configuration." + key, name);
        add("fogged.configuration." + key + ".tooltip", tooltip);
    }

    private static String name(String path) {
        return NAMES.getOrDefault(path, ModLanguageProvider.name(path));
    }
}
