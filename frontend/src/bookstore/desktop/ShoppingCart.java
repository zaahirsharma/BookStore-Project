package bookstore.desktop;

import javafx.collections.FXCollections;
import javafx.collections.ObservableList;

import java.util.HashMap;
import java.util.List;

import static bookstore.desktop.Models.*;

final class ShoppingCart {
    private static final int MAX_LINES = 50;
    private static final int MAX_COPIES_PER_LINE = 99;

    private final ObservableList<CartLine> entries = FXCollections.observableArrayList();
    private final ObservableList<CartLine> view = FXCollections.unmodifiableObservableList(entries);

    ObservableList<CartLine> lines() {
        return view;
    }

    int quantity(Book book, Mode mode) {
        int index = indexOf(book.id(), mode);
        return index < 0 ? 0 : entries.get(index).quantity();
    }

    int copies(Book book) {
        return quantity(book, Mode.BUY) + quantity(book, Mode.RENT);
    }

    int limit(Book book, Mode mode) {
        int current = quantity(book, mode);
        if (current == 0 && entries.size() >= MAX_LINES) {
            return 0;
        }
        int stockForMode = book.availableCopies() - quantity(book, mode == Mode.BUY ? Mode.RENT : Mode.BUY);
        return Math.clamp(stockForMode, 0, MAX_COPIES_PER_LINE);
    }

    boolean setQuantity(Book book, Mode mode, int quantity) {
        int index = indexOf(book.id(), mode);
        int previous = index < 0 ? 0 : entries.get(index).quantity();
        if (quantity < 0 || (quantity > previous && quantity > limit(book, mode))) {
            return false;
        }
        if (quantity != previous) {
            if (quantity == 0) {
                entries.remove(index);
            } else if (index == -1) {
                entries.add(new CartLine(book, mode, quantity));
            } else {
                entries.set(index, new CartLine(book, mode, quantity));
            }
        }
        return true;
    }

    void updateBooks(List<Book> books) {
        if (entries.isEmpty()) {
            return;
        }
        var fresh = new HashMap<String, Book>();
        books.forEach(book -> fresh.put(book.id(), book));
        for (int index = 0; index < entries.size(); index++) {
            CartLine line = entries.get(index);
            Book latest = fresh.get(line.book().id());
            if (latest != null && !line.book().equals(latest)) {
                entries.set(index, new CartLine(latest, line.mode(), line.quantity()));
            }
        }
    }

    long estimate() {
        return entries.stream().mapToLong(CartLine::amount).sum();
    }

    int copies(Mode mode) {
        return entries.stream().filter(line -> line.mode() == mode).mapToInt(CartLine::quantity).sum();
    }

    void clear() {
        entries.clear();
    }

    private int indexOf(String bookId, Mode mode) {
        for (int index = 0; index < entries.size(); index++) {
            CartLine line = entries.get(index);
            if (line.mode() == mode && line.book().id().equals(bookId)) {
                return index;
            }
        }
        return -1;
    }
}
