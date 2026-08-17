package com.vellum.workbench.samples.extlibrary;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.List;
import java.util.Random;
import org.eclipse.emf.ecore.resource.Resource;
import org.eclipse.emf.examples.extlibrary.Book;
import org.eclipse.emf.examples.extlibrary.BookCategory;
import org.eclipse.emf.examples.extlibrary.BookOnTape;
import org.eclipse.emf.examples.extlibrary.Borrower;
import org.eclipse.emf.examples.extlibrary.EXTLibraryFactory;
import org.eclipse.emf.examples.extlibrary.Employee;
import org.eclipse.emf.examples.extlibrary.Library;
import org.eclipse.emf.examples.extlibrary.Magazine;
import org.eclipse.emf.examples.extlibrary.Person;
import org.eclipse.emf.examples.extlibrary.VideoCassette;
import org.eclipse.emf.examples.extlibrary.Writer;

/**
 * The deterministic Extended Library data generator: builds a synthetic {@code Library} graph (books, writers,
 * borrowers, video cassettes, magazines, books-on-tape, branch libraries, employees) sized and seeded by
 * {@link GeneratorParameters}. It is the workbench home of the reference {@code LibraryTestDataGenerator} —
 * refactored from a {@code main()} that wrote XMI to a file into a service that populates an EMF {@link Resource},
 * so the deploy wizard can feed the graph straight into {@code EmfModelMapper} and provision it as a Vellum project.
 *
 * <p>With {@link GeneratorParameters#defaults()} and the fixed seed, the object graph reproduces the reference
 * generator's output: the elements are created in the same order (branches, then writers, books, borrowers, video
 * cassettes, magazines, books-on-tape, employees, borrowed-item assignment), so the seeded {@link Random} draws the
 * same sequence. This deliberately exercises the interesting corners of the metamodel for the Vellum EMF kit: the
 * {@code Library} "people" FeatureMap group (writers/employees/borrowers), the {@code Book.author}/{@code Writer.books}
 * and {@code Lendable.borrowers}/{@code Borrower.borrowed} eOpposites, the {@code BookCategory} enum, and
 * cross-references (video cast, book-on-tape reader) into contained people.
 */
public final class ExtendedLibraryGenerator {

    private static final EXTLibraryFactory FACTORY = EXTLibraryFactory.eINSTANCE;

    /** Fixed employee counts mirroring the reference generator: five at the main library, three per branch. */
    private static final int MAIN_EMPLOYEES = 5;
    private static final int BRANCH_EMPLOYEES = 3;

    private final GeneratorParameters parameters;
    private final Random random;

    public ExtendedLibraryGenerator(GeneratorParameters parameters) {
        this.parameters = parameters;
        this.random = new Random(parameters.seed());
    }

    public GeneratorParameters parameters() {
        return parameters;
    }

    /**
     * Populate {@code resource} with a freshly-generated Extended Library graph: one main {@code Library} root (plus
     * {@link GeneratorParameters#branches()} contained branch libraries), stocked and cross-linked per the parameters.
     * Deterministic for a given {@link GeneratorParameters#seed()}.
     */
    public void populate(Resource resource) {
        Library main = FACTORY.createLibrary();
        main.setName("Metropolitan Central Library");
        main.setAddress("100 Library Plaza, New York, NY 10001");

        List<Library> branches = createBranches(main, parameters.branches());

        // Order matches the reference generator so the seeded draw sequence (and thus the output) is reproducible.
        List<Writer> writers = createWriters(main, parameters.writers());
        createBooks(main, writers, parameters.books());
        List<Borrower> borrowers = createBorrowers(main, parameters.borrowers());
        createVideoCassettes(main, parameters.videoCassettes());
        createMagazines(main, parameters.magazines());
        createBooksOnTape(main, writers, parameters.booksOnTape());

        if (parameters.employees()) {
            createEmployees(main, MAIN_EMPLOYEES);
            for (Library branch : branches) {
                createEmployees(branch, BRANCH_EMPLOYEES);
            }
        }

        assignBorrowedItems(main, borrowers);

        resource.getContents().add(main);
    }

    /** The first two branches carry the reference generator's fixed names/addresses; any beyond are generated. */
    private List<Library> createBranches(Library main, int count) {
        List<Library> branches = new ArrayList<>();
        String[][] fixed = {
                {"Downtown Branch", "250 Commerce Street, New York, NY 10002"},
                {"Riverside Branch", "500 River Road, New York, NY 10003"},
        };
        for (int i = 0; i < count; i++) {
            Library branch = FACTORY.createLibrary();
            if (i < fixed.length) {
                branch.setName(fixed[i][0]);
                branch.setAddress(fixed[i][1]);
            } else {
                branch.setName("Branch " + (i + 1));
                branch.setAddress(generateAddress());
            }
            main.getBranches().add(branch);
            branches.add(branch);
        }
        return branches;
    }

    private List<Writer> createWriters(Library library, int count) {
        List<Writer> writers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Writer writer = FACTORY.createWriter();
            writer.setFirstName(getRandomElement(FIRST_NAMES));
            writer.setLastName(getRandomElement(LAST_NAMES));
            writer.setAddress(generateAddress());
            library.getWriters().add(writer);
            writers.add(writer);
        }
        return writers;
    }

    private void createBooks(Library library, List<Writer> writers, int count) {
        int mystery = 0;
        int scifi = 0;
        int bio = 0;
        for (int i = 0; i < count; i++) {
            Book book = FACTORY.createBook();
            BookCategory category;
            String title;
            if (i % 3 == 0) {
                category = BookCategory.MYSTERY_LITERAL;
                title = MYSTERY_TITLES[mystery % MYSTERY_TITLES.length] + " " + (mystery / MYSTERY_TITLES.length + 1);
                mystery++;
            } else if (i % 3 == 1) {
                category = BookCategory.SCIENCE_FICTION_LITERAL;
                title = SCIFI_TITLES[scifi % SCIFI_TITLES.length] + " " + (scifi / SCIFI_TITLES.length + 1);
                scifi++;
            } else {
                category = BookCategory.BIOGRAPHY_LITERAL;
                title = BIOGRAPHY_TITLES[bio % BIOGRAPHY_TITLES.length] + " " + (bio / BIOGRAPHY_TITLES.length + 1);
                bio++;
            }
            book.setTitle(title);
            book.setCategory(category);
            book.setPages(150 + random.nextInt(400));
            book.setPublicationDate(generateRandomDate(1980, 2024));
            book.setCopies(1 + random.nextInt(5));
            if (!writers.isEmpty()) {
                book.setAuthor(writers.get(i % writers.size()));
            }
            library.getStock().add(book);
        }
    }

    private List<Borrower> createBorrowers(Library library, int count) {
        List<Borrower> borrowers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Borrower borrower = FACTORY.createBorrower();
            borrower.setFirstName(getRandomElement(FIRST_NAMES));
            borrower.setLastName(getRandomElement(LAST_NAMES));
            borrower.setAddress(generateAddress());
            library.getBorrowers().add(borrower);
            borrowers.add(borrower);
        }
        return borrowers;
    }

    private void createVideoCassettes(Library library, int count) {
        List<Person> people = availablePeople(library);
        for (int i = 0; i < count; i++) {
            VideoCassette video = FACTORY.createVideoCassette();
            video.setTitle(VIDEO_TITLES[i % VIDEO_TITLES.length]);
            video.setMinutesLength(60 + random.nextInt(120));
            video.setPublicationDate(generateRandomDate(1990, 2024));
            video.setCopies(1 + random.nextInt(3));
            video.setDamaged(random.nextDouble() < 0.1);
            if (!people.isEmpty()) {
                int castSize = 1 + random.nextInt(Math.min(5, people.size()));
                for (int j = 0; j < castSize; j++) {
                    Person member = people.get(random.nextInt(people.size()));
                    if (!video.getCast().contains(member)) {
                        video.getCast().add(member);
                    }
                }
            }
            library.getStock().add(video);
        }
    }

    private void createMagazines(Library library, int count) {
        for (int i = 0; i < count; i++) {
            Magazine magazine = FACTORY.createMagazine();
            magazine.setTitle(MAGAZINE_TITLES[i % MAGAZINE_TITLES.length]);
            magazine.setIssuesPerYear(4 + random.nextInt(45));
            magazine.setPublicationDate(generateRandomDate(2020, 2024));
            library.getStock().add(magazine);
        }
    }

    private void createBooksOnTape(Library library, List<Writer> writers, int count) {
        List<Person> people = availablePeople(library);
        for (int i = 0; i < count; i++) {
            BookOnTape bookOnTape = FACTORY.createBookOnTape();
            bookOnTape.setTitle(AUDIO_TITLES[i % AUDIO_TITLES.length]);
            bookOnTape.setMinutesLength(180 + random.nextInt(600));
            bookOnTape.setPublicationDate(generateRandomDate(2000, 2024));
            bookOnTape.setCopies(1 + random.nextInt(3));
            bookOnTape.setDamaged(random.nextDouble() < 0.05);
            if (!writers.isEmpty()) {
                bookOnTape.setAuthor(writers.get(random.nextInt(writers.size())));
            }
            if (!people.isEmpty()) {
                bookOnTape.setReader(people.get(random.nextInt(people.size())));
            }
            library.getStock().add(bookOnTape);
        }
    }

    private List<Employee> createEmployees(Library library, int count) {
        List<Employee> employees = new ArrayList<>();
        Employee manager = null;
        for (int i = 0; i < count; i++) {
            Employee employee = FACTORY.createEmployee();
            employee.setFirstName(getRandomElement(FIRST_NAMES));
            employee.setLastName(getRandomElement(LAST_NAMES));
            employee.setAddress(generateAddress());
            if (i == 0) {
                manager = employee;
            } else if (manager != null) {
                employee.setManager(manager);
            }
            library.getEmployees().add(employee);
            employees.add(employee);
        }
        return employees;
    }

    /**
     * Each borrower borrows 0-3 books, respecting copy availability; sets the Lendable/Borrower eOpposite.
     *
     * <p>Draws from the {@code stock} (filtered to {@code Book}) rather than {@code Library.getBooks()}: the metamodel
     * declares {@code books} as a derived, non-volatile feature with no hand-written implementation, so the generated
     * getter returns empty. Filtering stock keeps the model fully generated (no {@code @generated NOT} edits) while
     * still exercising the borrow eOpposite.
     */
    private void assignBorrowedItems(Library library, List<Borrower> borrowers) {
        List<Book> books = new ArrayList<>();
        for (Object item : library.getStock()) {
            if (item instanceof Book book) {
                books.add(book);
            }
        }
        if (books.isEmpty()) {
            return;
        }
        int borrowed = 0;
        for (Borrower borrower : borrowers) {
            int itemsToBorrow = random.nextInt(4);
            for (int i = 0; i < itemsToBorrow && borrowed < books.size(); i++) {
                Book book = books.get(borrowed % books.size());
                if (book.getCopies() > book.getBorrowers().size()) {
                    borrower.getBorrowed().add(book);
                    borrowed++;
                }
            }
        }
    }

    /** People already contained in the library (writers, borrowers, employees) usable as cast/reader references. */
    private static List<Person> availablePeople(Library library) {
        List<Person> people = new ArrayList<>();
        people.addAll(library.getWriters());
        people.addAll(library.getBorrowers());
        people.addAll(library.getEmployees());
        return people;
    }

    private String generateAddress() {
        int number = 100 + random.nextInt(9900);
        String street = getRandomElement(STREET_NAMES);
        String city = getRandomElement(CITIES);
        int zip = 10000 + random.nextInt(90000);
        return number + " " + street + ", " + city + ", " + zip;
    }

    private Date generateRandomDate(int startYear, int endYear) {
        Calendar cal = Calendar.getInstance();
        int year = startYear + random.nextInt(endYear - startYear + 1);
        int month = random.nextInt(12);
        int day = 1 + random.nextInt(28);
        cal.set(year, month, day);
        return cal.getTime();
    }

    private <T> T getRandomElement(T[] array) {
        return array[random.nextInt(array.length)];
    }

    // ---- Synthetic-content pools (from the reference LibraryTestDataGenerator) -------------------------------

    private static final String[] FIRST_NAMES = {
            "James", "Mary", "John", "Patricia", "Robert", "Jennifer", "Michael", "Linda",
            "William", "Elizabeth", "David", "Barbara", "Richard", "Susan", "Joseph", "Jessica",
            "Thomas", "Sarah", "Charles", "Karen", "Christopher", "Nancy", "Daniel", "Lisa",
            "Matthew", "Betty", "Anthony", "Margaret", "Mark", "Sandra", "Donald", "Ashley",
            "Steven", "Kimberly", "Paul", "Emily", "Andrew", "Donna", "Joshua", "Michelle",
            "Kenneth", "Dorothy", "Kevin", "Carol", "Brian", "Amanda", "George", "Melissa",
            "Edward", "Deborah", "Ronald", "Stephanie", "Timothy", "Rebecca", "Jason", "Sharon"
    };

    private static final String[] LAST_NAMES = {
            "Smith", "Johnson", "Williams", "Brown", "Jones", "Garcia", "Miller", "Davis",
            "Rodriguez", "Martinez", "Hernandez", "Lopez", "Gonzalez", "Wilson", "Anderson",
            "Thomas", "Taylor", "Moore", "Jackson", "Martin", "Lee", "Perez", "Thompson",
            "White", "Harris", "Sanchez", "Clark", "Ramirez", "Lewis", "Robinson", "Walker",
            "Young", "Allen", "King", "Wright", "Scott", "Torres", "Nguyen", "Hill", "Flores",
            "Green", "Adams", "Nelson", "Baker", "Hall", "Rivera", "Campbell", "Mitchell"
    };

    private static final String[] MYSTERY_TITLES = {
            "The Silent Witness", "Death in the Shadows", "The Last Clue", "Murder at Midnight",
            "The Missing Heir", "Cold Case Files", "The Detective's Dilemma", "Secrets Unveiled",
            "The Crime Scene", "Fatal Obsession", "The Hidden Truth", "Dark Alleys",
            "The Perfect Crime", "Vanishing Point", "The Suspect List", "Deadly Deception",
            "The Investigation", "Shadow of Doubt", "The Evidence Room", "Twisted Fate",
            "The Innocent Killer", "Blood Trail", "The Anonymous Tip", "Mystery Manor",
            "The Coded Message", "Unsolved Mysteries", "The Night Stalker", "Crimson Clues"
    };

    private static final String[] SCIFI_TITLES = {
            "Beyond the Stars", "The Last Colony", "Quantum Dreams", "Android Awakening",
            "Space Odyssey", "The Time Paradox", "Alien Encounter", "Future World",
            "The Cosmic Journey", "Digital Minds", "Starship Commander", "The Clone Wars",
            "Parallel Universe", "The Robot Revolution", "Galactic Empire", "Warp Speed",
            "The AI Uprising", "Moon Base Alpha", "The Singularity", "Terraforming Mars",
            "Virtual Reality", "The Cyborg Chronicles", "Interstellar Travel", "The Void",
            "Nano Technology", "The Space Station", "Dark Matter", "The Genesis Project"
    };

    private static final String[] BIOGRAPHY_TITLES = {
            "A Life Remembered", "The Journey Within", "Rising from Nothing", "My Story",
            "Against All Odds", "The Making of a Legend", "Memoirs of a Pioneer", "Trailblazer",
            "The Untold Story", "Behind the Scenes", "A Path Less Traveled", "The Visionary",
            "Life's Lessons", "The Autobiography", "Humble Beginnings", "The Legacy",
            "In Their Own Words", "The Remarkable Life", "From Dreams to Reality", "The Pioneer",
            "A Life of Service", "The Innovator", "Personal Reflections", "The Inspirational Journey",
            "Breaking Barriers", "The Champion's Story", "Living History", "The Extraordinary Life"
    };

    private static final String[] VIDEO_TITLES = {
            "The Great Adventure", "Love in Paris", "Action Heroes", "Comedy Night",
            "The Documentary", "Horror House", "Family Fun", "Drama Queens",
            "Sports Highlights", "Nature's Beauty", "Historical Events", "Musical Journey",
            "Thriller Night", "Kids Collection", "Animation World", "Sci-Fi Classics",
            "Western Tales", "War Stories", "Romance Collection", "Mystery Theatre",
            "Educational Series", "Travel Adventures", "Cooking Shows", "Dance Fever",
            "Art Documentary", "Science Explained", "Wildlife Safari", "Ocean Depths",
            "Mountain Climbers", "Desert Journeys", "Arctic Expedition", "Jungle Tales",
            "City Life", "Rural America", "European Tour", "Asian Adventures",
            "African Safari", "Australian Outback", "South American Journey", "Island Paradise",
            "Space Exploration", "Deep Sea Diving", "Sky Diving Adventures", "Racing Legends",
            "Boxing Champions", "Football Classics", "Baseball Memories", "Basketball Legends",
            "Tennis Masters", "Golf Tournaments"
    };

    private static final String[] MAGAZINE_TITLES = {
            "Tech Today", "Science Weekly", "Nature's World", "Business Insider",
            "Health & Fitness", "Travel Explorer", "Food & Wine", "Fashion Forward",
            "Home & Garden", "Sports Illustrated", "Entertainment Weekly", "News Digest",
            "Art Review", "Music Monthly", "Film Quarterly", "Gaming World",
            "Auto Magazine", "Aviation Weekly", "Photography Today", "Architecture Digest",
            "Interior Design", "Outdoor Living", "Parenting Guide", "Pet World",
            "Craft Ideas", "DIY Projects", "Cooking Light", "Wine Spectator",
            "Running Times", "Cycling Weekly", "Yoga Journal", "Meditation Monthly",
            "Psychology Today", "History Channel", "Geography Explorer", "Astronomy Now",
            "Chemistry World", "Physics Review", "Biology Today", "Mathematics Monthly",
            "Engineering News", "Computer World", "Software Developer", "Web Design",
            "Mobile Tech", "AI Review", "Robotics Today", "Space Quarterly",
            "Marine Biology", "Environmental Science"
    };

    private static final String[] AUDIO_TITLES = {
            "Spoken Words", "The Narrator's Tale", "Audio Adventures", "Listening Room",
            "Voice Stories", "The Spoken Library", "Audio Classics", "Earbook Collection",
            "The Reader's Voice", "Sound Stories", "Audio Drama", "Voice Actors",
            "Audiobook Express", "The Listening Experience", "Sound Library", "Voice Library",
            "Audio Collection", "Spoken Literature", "The Audio Experience", "Listening Adventures",
            "Voice Journey", "Audio Treasures", "Sound Classics", "The Spoken Word",
            "Audio Journey", "Voice Collection", "Sound Adventures", "Listening Classics",
            "Audio Tales", "Voice Stories Collection", "Sound Treasures", "The Audio Library",
            "Listening Journey", "Voice Adventures", "Sound Collection", "Audio Classics Collection",
            "The Voice Library", "Sound Stories Collection", "Audio Adventures Collection", "Listening Treasures",
            "Voice Classics", "Sound Journey", "Audio Experience", "The Listening Library",
            "Voice Treasures", "Sound Classics Collection", "Audio Stories", "Listening Collection",
            "Voice Experience", "Sound Adventures Collection"
    };

    private static final String[] STREET_NAMES = {
            "Main Street", "Oak Avenue", "Maple Drive", "Cedar Lane", "Pine Road",
            "Elm Street", "Birch Boulevard", "Willow Way", "Cherry Circle", "Walnut Court",
            "Hickory Hill", "Spruce Street", "Ash Avenue", "Poplar Place", "Chestnut Lane"
    };

    private static final String[] CITIES = {
            "New York", "Los Angeles", "Chicago", "Houston", "Phoenix", "Philadelphia",
            "San Antonio", "San Diego", "Dallas", "San Jose", "Austin", "Jacksonville",
            "Fort Worth", "Columbus", "San Francisco", "Charlotte", "Indianapolis", "Seattle"
    };
}
