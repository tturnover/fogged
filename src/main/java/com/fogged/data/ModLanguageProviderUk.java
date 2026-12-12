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
        add("fogged.tooltip.air_intake.behaviour2", "Потребує вставленого блока-_фільтра_, що з часом _забивається_ й потребує заміни.");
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

        configCommonMurk();
        configWorldChanges();
        configCommonCompressor();
        configCommonPockets();
        configCommonCompat();
        configClientPlane();
        configCommonSuffocation();
        configCommonPillars();
        configClientCompat();
        configClientDebug();
    }

    private void configCommonMurk() {
        cfg("dimensions", "Виміри з імлою",
                "Ідентифікатори вимірів, у яких існує імла, по одному на рядок. Там, де їх немає в списку, "
                        + "імли немає взагалі. \"*\" означає всі виміри.");
        cfg("planeHeightSchedule", "Розклад висоти поверхні",
                "Один запис \"день=висота\" на рядок; поверхня плавно переходить між ними з плином днів.");
        cfg("planeHeightCycle", "Циклічний розклад висоти",
                "Повторювати розклад туди й назад замість того, щоб назавжди тримати останню висоту.");
        cfg("overdayOffsetNoon", "Добове зміщення опівдні",
                "Висота, додана до розкладу опівдні -- нижня точка добового коливання.");
        cfg("overdayOffsetMidnight", "Добове зміщення опівночі",
                "Висота, додана до розкладу опівночі -- верхня точка добового коливання.");
        cfg("fogDistance", "Дальність туману під площиною",
                "Наскільки далеко видно (у блоках) під поверхнею. Менше = густіша каламуть.");
    }

    // What the murk does to the world: snuffing, scouring and turning blocks and items.
    private void configWorldChanges() {
        cfg("enableWorldChanges", "Змінювати світ",
                "Головний вимикач усього, що каламуть робить із блоками й предметами під поверхнею: гасить "
                        + "вогонь, забирає речі, перетворює їх на інші. Вимкнено — світ лишається таким, "
                        + "яким його збудували.");
        cfg("worldChangeSkip", "Недоторканий шар",
                "Скільки блоків одразу під поверхнею каламуть не чіпає.");
        cfg("worldChangeDelaySeconds", "Час роботи",
                "Скільки секунд блок або кинутий стос парує в каламуті, перш ніж змінитися. 0 — змінюється "
                        + "одразу. Вогонь і пристрої гаснуть негайно в будь-якому разі.");
        cfg("enableExtinguish", "Гасіння вогню",
                "Каламуть гасить вогонь під поверхнею: вогонь зникає, лава застигає, смолоскипи падають, "
                        + "а пристрої нижче згасають і втрачають паливо.");
        cfg("snuffedDevices", "Пристрої, які гасить туман",
                "Пристрої з вогнем, які каламуть гасить: кожен згасає, його таймер горіння обнуляється, "
                        + "а паливо викидається.\n"
                        + "По одному запису на рядок: ідентифікатор блока або тег блоків із '#' на "
                        + "початку. '*' відповідає будь-якому набору символів, 'minecraft:' можна не "
                        + "писати. Запис для відсутнього моду просто ігнорується.\n"
                        + "Додається до #fogged:snuffed_devices, який питають незалежно від того, чи "
                        + "названо його тут: у тому тезі всі відомі моду пічки — ванільні, Create та "
                        + "вогнище й бойлер Cold Sweat, які душаться, а не гасяться, тож паливо вже в баку "
                        + "лишається, — і він їде в датапаку «Гасіння пристроїв».\n"
                        + "furnace\n"
                        + "simulated:*_portable_engine");
        configScourAndTransforms();
    }

    private void configScourAndTransforms() {
        cfg("enableScour", "Знищення блоків",
                "Каламуть прибирає речі під поверхнею: усе зі списку нижче, без випадіння, і ріллю, яка "
                        + "стає землею й втрачає посаджене.");
        cfg("scourAllPlants", "В'янути все живе",
                "Усе, що росте, зникає під поверхнею, з будь-якого мода, за тим, чим блок є, а не за його id: "
                        + "квіти, саджанці, трави, посіви, гриби, ліани, листя. Вимкнено — кожен треба назвати у списку.");
        cfg("scouredBlocks", "Блоки, які знищує туман",
                "Додаткові блоки, які каламуть ламає під поверхнею, поверх вбудованого очищення. Ламає без "
                        + "випадіння.\n"
                        + "По одному ідентифікатору блока на запис; '*' відповідає будь-якому набору "
                        + "символів, а '#' на початку означає тег. 'minecraft:' можна не писати.\n"
                        + "Додається до #fogged:scoured, який питають незалежно від того, чи названо його "
                        + "тут: у тому тезі рослини, які каламуть в'ялить, і він їде в датапаку «Здирання "
                        + "рослин». Порожній список їх не спиняє: вимкніть той датапак або вбережіть блок "
                        + "через #fogged:scour_immune.\n"
                        + "cobweb\n"
                        + "create:*_casing");
        cfg("enableTransforms", "Увімкнути перетворення",
                "Головний вимикач списку перетворень. Вимкнено — каламуть нічого ні на що не змінює, а "
                        + "JEI перестає їх показувати; сам список зберігається.");
        cfg("transforms", "Перетворення каламуті",
                "На що каламуть перетворює речі під поверхнею -- і покладені блоки, і кинуті стопки, з "
                        + "одного списку.\n"
                        + "Синтаксис: [кількість] з = [кількість] на [@глибина] [!silent]\n"
                        + "з: ідентифікатор блока чи предмета, ідентифікатор із '*', або '#' тег. "
                        + "'minecraft:' можна не писати.\n"
                        + "на: один ідентифікатор. БЛОК замінює покладений блок і зберігає спільні "
                        + "властивості; ПРЕДМЕТ ламає його й випадає замість нього.\n"
                        + "кількість: скільки віддає кинута стопка і скільки отримує навзамін. Від 1 до "
                        + "64. Кількості стосуються стопок: запис із кількістю не чіпає покладені блоки, "
                        + "хіба що це число предметів, які випадуть зі зламаного блока.\n"
                        + "@глибина: лише на стільки блоків нижче поверхні. Рухається разом із поверхнею. "
                        + "Від 0 до 512.\n"
                        + "!silent: не показувати в JEI. Усе інше показане там.\n"
                        + "coal_ore=stone !silent\n"
                        + "moss_block=coarse_dirt @50\n"
                        + "4 diamond=2 dirt\n"
                        + "#minecraft:leaves=1 stick !silent\n"
                        + "create:*_casing=mud @20");
        cfg("itemTransforms", "Перетворення предметів",
                "Заміни \"з=на\" для кинутих предметів, за ідентифікатором. Усі показані в JEI.");
    }

    private void configCommonCompressor() {
        cfg("compressorFillRate", "Швидкість наповнення на компресор",
                "Скільки блоків повітря за секунду накачує один компресор на повній потужності; один забір дає якраз стільки. Кілька в одному приміщенні складаються. Повне приміщення тримає повітря й без живлення.");
        cfg("intakeFilters", "Фільтри заборів",
                "Що забір повітря бере за фільтр і скільки блоків каламуті той очищає, поки не заб'ється: id предмета чи #тег, '=', місткість. Лише повні блоки.");
        cfg("intakeFilterCleanRate", "Очищення фільтра в чистому повітрі",
                "Скільки блоків каламуті за секунду скидає фільтр поза каламуттю, у заборі чи поставлений блоком. Забитий фільтр знову звільняється. 0 = ніколи.");
        cfg("airLeakRate", "Втрата повітря крізь дірку",
                "Скільки блоків повітря за секунду виходить із приміщення чи кишені крізь кожну відкриту грань дірки нижче лінії повітря, тож що більша дірка, то швидше. Виходить, поки лінія не підніметься до дірки -- або, з діркою в стелі, поки не вийде все.");
        cfg("intakeDuctLossPercent", "Втрата на повітропровід",
                "Відсоток потоку забору, втрачений на кожному повітропроводі між ним і компресором. Накопичується.");
        cfg("compressorFilterFePerBlock", "FE на фільтрацію, на блок",
                "Скільки FE витрачає FE-компресор на кожен блок повітря, який накачує. Повне приміщення нічого не коштує.");
        cfg("kineticStress", "Навантаження під час накачування",
                "Навантаження (SU), яке кінетичний повітряний компресор дає мережі, поки накачує, за будь-якої швидкості. Коли приміщення повне -- жодного.");
    }

    private void configCommonPockets() {
        cfg("enableAirPockets", "Захоплені повітряні кишені",
                "Коли каламуть піднімається над простором із повітрям -- будинком, водолазним дзвоном, печерою -- повітря лишається в ньому над верхом найнижчого отвору, без жодного компресора. Вимкнено -- під поверхнею повітря тримає лише приміщення компресора.");
        cfg("pocketMaxVolume", "Найбільший простір, що тримає повітря",
                "Скільки блоків об'єму в найбільшому просторі, який зберігає повітря, коли над ним піднімається каламуть. Більші затоплюються.");
    }

    private void configCommonCompat() {
        cfg("sableBuoyancy", "Тримати кораблі на каламуті",
                "Кораблі й машини плавають на каламуті, як плавали б на воді: кожен блок-поплавок під "
                        + "поверхнею виштовхує назад та каламуть, яку він витісняє. Не діє, коли каламуть "
                        + "перевернуто вгору.");
        cfg("sableFloatBlocks", "Блоки, що тримають на воді",
                "Блоки, які тримають корабель, і наскільки міцно кожен, у вигляді \"блок=сила\" — типово "
                        + "вовна. Сила множить щільність каламуті саме для цього блока; її можна не писати, тоді 1, "
                        + "а 0 вилучає блок із тегу, що його охоплює. \"weight\" бере масу блока за Sable, "
                        + "тож він несе рівно себе, а \"weight*2\" — удвічі більше. Піднімають лише "
                        + "перелічені блоки; усе інше на борту є просто вагою. Ідентифікатори, '#теги', шаблони.\n"
                        + "Типово — вовна, названа просто у списку; власний тег мода #fogged:floats їде "
                        + "порожнім, щоб інший мод додав до нього свій матеріал корпусу з силою 1.");
        cfg("sableMurkDensity", "Щільність каламуті",
                "Наскільки щільна каламуть, в одиницях Sable, де звичайний блок має масу 1 і об'єм 1: один "
                        + "занурений блок-поплавок тримає стільки маси корабля. Підніміть, щоб корабель "
                        + "плавав на меншій кількості вовни. 0 — жодної плавучості.");

        cfg("sableMurkDrag", "Гальмування каламуттю",
                "Яку частку швидкості зануреного корпусу каламуть забирає за секунду, коли всі його "
                        + "поплавки під поверхнею. При 0 кинутий у неї корабель хитається без кінця. "
                        + "Лише корпуси.");
        cfg("murkThirstScale", "Спрага в каламуті",
                "З Thirst Was Taken: як швидко гравець під поверхнею втрачає воду, як частка звичайного "
                        + "темпу. Каламуть — вологе місце; 0.25 — чверть звичайної спраги. 1 не чіпає "
                        + "спрагу. Без того мода нічого не робить.");
        cfg("murkColdness", "Холод у каламуті",
                "З Cold Sweat: наскільки холодніше гравцеві під поверхнею — яку частку тепла світу каламуть "
                        + "забирає. Тепло тут — запас світової температури над мінімальною придатною за "
                        + "Cold Sweat, тож шоста забирає шосту цього запасу: завжди холодніше, але ніколи "
                        + "не нижче, ніж світ уже був. 0 не чіпає температуру. Без того мода нічого не "
                        + "робить.");
    }

    private void configClientPlane() {
        cfg("motesPerTick", "Часток за тик",
                "Скільки часток кидається в каламуть щотика, поки ви всередині неї. Кожна живе близько "
                        + "пів секунди, тож це приблизно десята від того, що висить у повітрі водночас. "
                        + "0 залишає каламуть порожньою.");
        cfg("renderPlane", "Показувати розділову площину",
                "Малювати поверхню каламуті.");
        cfg("planeColor", "Колір площини",
                "Колір поверхні каламуті. Альфа ігнорується -- площина завжди непрозора.");
        cfg("foamColor", "Колір піни",
                "Колір піни навколо всього, що перетинає поверхню. Альфа задає її помітність.");
        cfg("foamWidth", "Ширина піни",
                "Наскільки далеко (у блоках) сягає піна від кожного краю. 0 вимикає її.");
        cfg("planeSoftOcclusion", "М'який край",
                "Розчиняти площину біля блоків, мобів, механізмів і проточної води замість різкого зрізу на поверхні та "
                        + "відкривати м'який отвір навколо всього, що її перетинає, разом із кораблями й "
                        + "машинами. Читає буфер глибини сцени, який інші мод-рендерери можуть замінити, "
                        + "тож вимкніть це першим, якщо каламуть виглядає неправильно.");
        cfg("murkDarkness", "Тінь площини",
                "Наскільки темнішим малюється світ під поверхнею — за глибиною під нею, з будь-якого боку, "
                        + "щоб освітлена сонцем земля й сонце шейдерпаку не лишались яскравими в каламуті. 0 не чіпає освітлення.");
        cfg("volumetricMurk", "Об'ємна каламуть",
                "Малювати каламуть під поверхнею як об'єм: повітря в герметичних кімнатах і сферах фільтрів "
                        + "лишається чистим, а каламуть темнішає з глибиною замість затемнення всього під "
                        + "поверхнею. Лише без шейдерпаку.");
        cfg("planeNearDither", "Дизеринг біля камери",
                "Розчиняти площину в піксельний дизеринг, коли камера наближається, щоб поверхня "
                        + "розкривалася навколо ока, а не ставала різким полотном, коли голова її перетинає.");
        cfg("vaporStrength", "Насиченість випарів",
                "Загальна прозорість туману. 0 повністю ховає випари.");
    }

    private void configCommonSuffocation() {
        cfg("playerSuffocation", "Задуха гравців",
                "Під поверхнею гравці тонуть: повітря спадає, далі йде шкода від утоплення.");
        cfg("airLossPerTick", "Втрата повітря за тік",
                "Скільки повітря гравець втрачає за тік із 300. Більше = швидше тоне.");
        cfg("depthScaling", "Посилення з глибиною",
                "Чим глибше, тим сильніше кусає каламуть: повітря спадає швидше, сфери дихання меншають.");
        cfg("depthScalingBlocks", "Крок глибини",
                "Скільки блоків під поверхнею складають один крок посилення. 0 вимикає його.");
        cfg("depthScalingPercent", "Відсоток на крок",
                "За крок: втрата повітря зростає на цей відсоток, радіус сфери фільтра спадає. Кроки множаться.");
        cfg("mobSuffocation", "Задуха мобів",
                "Недозволені моби не з'являються в каламуті й отримують шкоду, якщо затримуються там.");
        cfg("mobSpawnsInBreathingSpheres", "Моби з'являються у сферах дихання",
                "Сфери фільтра-сопла звільнені від заборони появи: моби з'являються в них, як і над поверхнею.");
        cfg("mobEscape", "Моби тікають із каламуті",
                "Моби, що задихаються, біжать до найближчої сфери дихання або лізуть угору до поверхні.");
        cfg("fogWalkerFilterBlacklist", "Фільтри, заборонені для туманохода",
                "Фільтри забору, які не вставляються в туманохід: ідентифікатор предмета на рядок або тег "
                        + "предметів із '#' на початку. Вставлений фільтр уловлює один блок каламуті за кожну "
                        + "секунду, що власник дихає нею крізь нього, глибше — швидше, тож його місткість — це "
                        + "скільки секунд він витримає одразу під поверхнею.");
        cfg("allowedMobs", "Моби, дозволені під туманом",
                "Кому можна жити в каламуті: ідентифікатор істоти на рядок або тег істот із '#' на "
                        + "початку. Простір імен 'minecraft:' можна не писати. Типово — вартовий, названий "
                        + "просто тут, щоб з ним можна було посперечатися, і #fogged:breathes_murk, який їде "
                        + "порожнім, щоб до нього доєдналися інші моди. #minecraft:aquatic одним рядком "
                        + "оживляє море.");
        cfg("mobSuffocateDelaySeconds", "Затримка задухи мобів",
                "Скільки секунд недозволений моб витримує в каламуті до першої шкоди.");
        cfg("mobSuffocateDamage", "Шкода від задухи мобів",
                "Шкода щосекунди після затримки. 2.0 = одне серце.");
    }

    private void configCommonPillars() {
        cfg("generatePillars", "Створювати карстові стовпи",
                "Піднімати групи кам'яних веж від корінної породи до найвищого рівня каламуті.");
        cfg("pillarBlock", "Блок стовпа",
                "Ідентифікатор блока, з якого будуються вежі. Якщо такого немає, буде камінь.");
        cfg("pillarGroupSpacing", "Відстань між групами стовпів",
                "Середня відстань у блоках між сусідніми групами веж. Оскільки групи стоять на сітці, частота зустрічей падає як квадрат цього значення.");
        cfg("pillarSpawnGroup", "Група біля появи",
                "Завжди розміщувати одну групу в межах ста блоків від точки появи, хоч якими рідкісними вони налаштовані деінде.");
        cfg("pillarRidgeChance", "Пасма стовпів",
                "Частка груп, що шикують вежі вздовж однієї лінії, як пасмо, замість розкидати їх скупченням острівців.");
        cfg("pillarRadiusMin", "Найтонший стовп",
                "Радіус найтоншої вежі у блоках.");
        cfg("pillarRadiusMax", "Найтовщий стовп",
                "Радіус найтовщої вежі у блоках.");
        cfg("pillarGreenery", "Зелень на стовпах",
                "Вкривати травою рівні місця вежі -- вершину та приступки -- і засівати їх рослинами. Стрімкі стіни лишаються голими.");
        cfg("pillarClimate", "Убрання стовпів за кліматом",
                "Сніг та бурульки на холодних вежах, листя, ліани й кущі на теплих вологих, трава на решті.");
        cfg("pillarStoneBands", "Кам'яні шари стовпів",
                "Прошаровувати вежі гранітом, діоритом, андезитом, туфом і глибосланцем. Верстви вигинаються, спадають і виклинюються, а не йдуть смугами.");
        cfg("pillarTopMin", "Вершина стовпа, найнижча",
                "Найнижче, де може бути вершина вежі, у блоках від найвищого рівня каламуті: від'ємне — "
                        + "нижче нього, додатне — вище. Кожна вершина випадає між цим і найвищим.");
        cfg("pillarTopMax", "Вершина стовпа, найвища",
                "Найвище, наскільки вершина вежі здіймається над найвищим рівнем каламуті, у блоках. "
                        + "Рівне найнижчому — усі вежі рівно на цій висоті.");
        cfg("pillarTilt", "Нахил стовпів",
                "Найбільший нахил від вертикалі, у градусах. Кожна вежа нахиляється випадково до цієї межі.");
    }

    private void configClientCompat() {
        cfg("sableFoam", "Піна на підрівнях Sable",
                "Обводити піною кораблі та контрапції Sable. Без Sable не діє.");
        cfg("distantHorizons", "Каламуть над Distant Horizons",
                "Продовжує поверхню, її піну й імлу над LOD-ами Distant Horizons і ховає їх, поки камера в каламуті. Потрібен Distant Horizons 3.3.0 або новіший і жодного шейдерпаку.");
    }

    private void configClientDebug() {
        cfg("debugView", "Налагоджувальний вигляд",
                "Замінити площину сирим виглядом одного з буферів, що її формують.");
        cfg("debugHud", "Налагоджувальний надпис",
                "Малювати стан рендера (поверхня, згасання, знімок глибини, кількість отворів) у кутку.");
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
