package jp.kurowa.syndroid;

import java.util.ArrayDeque;
import java.util.Deque;

/** Undo/Redo履歴（スナップショット方式、Android依存なし） */
public class History<T> {
    private final Deque<T> undoStack = new ArrayDeque<T>();
    private final Deque<T> redoStack = new ArrayDeque<T>();
    private final int limit;

    public History(int limit) { this.limit = Math.max(1, limit); }

    /** 編集前の状態を記録する。新しい編集でRedo履歴は破棄。 */
    public void push(T stateBeforeEdit) {
        undoStack.push(stateBeforeEdit);
        while (undoStack.size() > limit) undoStack.removeLast();
        redoStack.clear();
    }
    public boolean canUndo() { return !undoStack.isEmpty(); }
    public boolean canRedo() { return !redoStack.isEmpty(); }
    public int undoSize() { return undoStack.size(); }

    /** 現在状態をRedoへ積んで、1つ前の状態を返す。無ければnull。 */
    public T undo(T current) {
        if (undoStack.isEmpty()) return null;
        redoStack.push(current);
        return undoStack.pop();
    }
    /** 現在状態をUndoへ積んで、やり直し先の状態を返す。無ければnull。 */
    public T redo(T current) {
        if (redoStack.isEmpty()) return null;
        undoStack.push(current);
        while (undoStack.size() > limit) undoStack.removeLast();
        return redoStack.pop();
    }
    public void clear() { undoStack.clear(); redoStack.clear(); }
}
