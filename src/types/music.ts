export type Song = {
  id: string;
  title: string;
  artist: string;
  album: string;
  duration: number;
  uri: string;
  albumId: string;
  artworkUri: string;
  year: number;
  trackNumber: number;
  discNumber: number;
};

export type Album = {
  id: string;
  title: string;
  artist: string;
  songCount: number;
  artworkUri: string;
};

export type Artist = {
  id: string;
  name: string;
  songCount: number;
  albumCount: number;
};
